// Windows and POSIX compatible PTP/IP backend
// Copyright 2024 by Daniel C (https://github.com/petabyt/libpict)
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <poll.h>
#include <time.h>
#include <sys/types.h>
#ifdef WIN32
	#include <winsock2.h>
	#include <ws2tcpip.h>
#else
	#include <sys/socket.h>
	#include <sys/select.h>
	#include <netinet/tcp.h>
	#include <netinet/in.h>
	#include <arpa/inet.h>
#endif
#include <libpict.h>

// FujiMonitor: the synchronous setup thread has one monotonic budget across
// connect, handshake, confirmation, command retries and secondary sockets.
extern int app_setup_remaining_ms(void);

static int wait_socket(int fd, short events, int timeout) {
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	int64_t until = (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000 + timeout;
	struct pollfd p = { .fd = fd, .events = events };
	for (;;) {
		int budget = app_setup_remaining_ms();
		if (!budget) return PTP_CLOSED;
		clock_gettime(CLOCK_MONOTONIC, &ts);
		int64_t left = until - (int64_t)ts.tv_sec * 1000 - ts.tv_nsec / 1000000;
		if (left <= 0) return 0;
		if (budget > 0 && left > budget) left = budget;
		// Secondary sockets are not published during connect. Check abort
		// even when their SYN is outstanding and no fd can be shut down yet.
		if (budget > 0 && left > 200) left = 200;
		int rc = poll(&p, 1, (int)left);
		if (rc == 0 || (rc < 0 && errno == EINTR)) continue;
		return rc > 0 && (p.revents & events) ? 1 : PTP_CLOSED;
	}
}

// Dump all communication to a file
//#define dump_comm(data, result, b) fwrite(data, 1, result, b->dump)
#define dump_comm(data, result, b)

struct PtpCommPriv {
	int fd;
	int evfd;
	int vidfd; // Some cameras have a mjpeg stream
	FILE *dump;
};

static int set_nonblocking_io(int fd, int enable) {
#ifdef WIN32
	return 0;
#else
	int flags = fcntl(fd, F_GETFL, 0);
	if (flags == -1)
		return -1;

	if (enable) {
		flags |= O_NONBLOCK;
	} else {
		flags &= ~O_NONBLOCK;
	}

	return fcntl(fd, F_SETFL, flags);
#endif
}

static int create_socket(struct PtpRuntime *r, const char *addr, int port, long timeout_sec) {
	if (!app_setup_remaining_ms()) return PTP_CLOSED;
	int rc;
	int sockfd = socket(AF_INET, SOCK_STREAM, 0);
	if (sockfd <= 0) {
		ptp_verbose_log(r, "Bad socket fd: %d %d\n", sockfd, errno);
		return -1;
	}

	if (r->set_extra_socket_settings != NULL) {
		rc = r->set_extra_socket_settings(r, sockfd);
		if (rc) {
			ptp_verbose_log(r, "Error binding to wifi network: %d\n", errno);
			close(sockfd);
			return rc;
		}
	}

	int yes = 1;
	// PTP/IP says that TCP_NODELAY must be set to true
	rc = setsockopt(sockfd, IPPROTO_TCP, TCP_NODELAY, (const void *)&yes, sizeof(int));
	if (rc < 0) {
		ptp_verbose_log(r, "Failed to set nodelay: %d\n", errno);
	}

	rc = setsockopt(sockfd, SOL_SOCKET, SO_REUSEADDR, (const void *)&yes, sizeof(int));
	if (rc < 0) {
		ptp_verbose_log(r, "Failed to set reuseaddr: %d\n", errno);
	}

	if (set_nonblocking_io(sockfd, 1) < 0) {
		close(sockfd);
		ptp_verbose_log(r, "Failed to set non-blocking IO\n");
		return -1;
	}

	ptp_verbose_log(r, "Connecting to %s:%d\n", addr, port);

	struct sockaddr_in sa;
	memset(&sa, 0, sizeof(sa));
	sa.sin_family = AF_INET;
	sa.sin_port = htons(port);
	if (inet_pton(AF_INET, addr, &(sa.sin_addr)) <= 0) {
		close(sockfd);
		ptp_verbose_log(r, "Failed to convert IP address\n");
		return -1;
	}

	struct timeval tv_rcv;
	tv_rcv.tv_sec = 5;
	tv_rcv.tv_usec = 0;
	rc = setsockopt(sockfd, SOL_SOCKET, SO_RCVTIMEO, (const void *)&tv_rcv, sizeof(tv_rcv));
	if (rc < 0) {
		ptp_verbose_log(r, "Failed to set rcvtimeo: %d", errno);
	}

	if (connect(sockfd, (struct sockaddr*)&sa, sizeof(sa)) < 0) {
		if (errno != EINPROGRESS) {
			ptp_verbose_log(r, "Failed to connect to socket %d\n", errno);
			close(sockfd);
			return -1;
		}
		rc = wait_socket(sockfd, POLLOUT, (int)timeout_sec * 1000);
		if (rc != 1) {
			ptp_verbose_log(r, "connect wait failed: %d\n", rc);
			close(sockfd);
			return -1;
		}
	}

	int so_error = 0;
	socklen_t len = sizeof(so_error);
	if (getsockopt(sockfd, SOL_SOCKET, SO_ERROR, (void *)&so_error, &len) < 0) {
		close(sockfd);
		ptp_verbose_log(r, "Failed to get socket options\n");
		return -1;
	}

	if (so_error == 0) {
		ptp_verbose_log(r, "Connection established %s:%d (%d)\n", addr, port, sockfd);
		set_nonblocking_io(sockfd, 0);
		return sockfd;
	}
	if (so_error == ECONNREFUSED) {
		ptp_verbose_log(r, "Connection refused - probably invalid IP\n");
	} else {
		ptp_verbose_log(r, "Failed to connect: %d\n", so_error);
	}

	close(sockfd);
	return -1;
}

static struct PtpCommPriv *init_comm(struct PtpRuntime *r) {
	if (r->comm_priv == NULL) {
		r->comm_priv = calloc(1, sizeof(struct PtpCommPriv));

#ifdef DUMP_COMM
#warning "Dumping all comms"
		((struct PtpIpBackend *)r->comm_backend)->dump = fopen("dump.bin", "wb");
		if (((struct PtpIpBackend *)r->comm_backend)->dump == NULL) abort();
#endif
	}

	// Max packet size for TCP
	r->max_packet_size = 0xffff;

	return r->comm_priv;
}

int ptpip_connect(struct PtpRuntime *r, const char *addr, int port, int extra_tmout) {
	extra_tmout += 2;

	int fd = create_socket(r, addr, port, extra_tmout);
	int budget = app_setup_remaining_ms();
	if (fd < 0 && (budget < 0 || budget > 500)) {
		ptp_error_log(r, "Failed to create socket, trying again");
		usleep(500 * 1000);
		fd = create_socket(r, addr, port, extra_tmout);
	}

	struct PtpCommPriv *b = init_comm(r);

	if (fd > 0) {
		b->fd = fd;
		r->io_kill_switch = 0;
		r->operation_kill_switch = 0;
		return 0;
	} else {
		b->fd = 0;
		return fd;
	}
}

int ptpip_connect_events(struct PtpRuntime *r, const char *addr, int port) {
	int fd = create_socket(r, addr, port, 3);
	if (fd > 0) set_nonblocking_io(fd, 1);
	struct PtpCommPriv *b = init_comm(r);
	if (fd > 0) {
		b->evfd = fd;
		return 0;
	} else {
		b->evfd = 0;
		return fd;
	}
}

int ptpip_connect_video(struct PtpRuntime *r, const char *addr, int port) {
	int fd = create_socket(r, addr, port, 3);
	// FujiMonitor: keep the liveview socket blocking. The frame reader uses
	// poll() with a timeout on the fd before taking the PTP mutex.
	struct PtpCommPriv *b = init_comm(r);
	if (fd > 0) {
		b->vidfd = fd;
		return 0;
	} else {
		b->vidfd = 0;
		return fd;
	}
}

// FujiMonitor: accessor used to poll the video socket without blocking the
// command channel.
int ptpip_cmd_fd(struct PtpRuntime *r) {
	if (r == NULL || r->comm_priv == NULL) return -1;
	struct PtpCommPriv *b = r->comm_priv;
	return b->fd;
}

int ptpip_video_fd(struct PtpRuntime *r) {
	if (r == NULL || r->comm_priv == NULL) return -1;
	struct PtpCommPriv *b = r->comm_priv;
	return b->vidfd;
}

// FujiMonitor: forcefully wake up any thread blocked in read()/select() on this
// runtime's sockets. Used only when the UI stops the session while a command is
// still in flight; the fds stay open and are closed later by ptpip_device_close().
void ptpip_abort(struct PtpRuntime *r) {
	if (r == NULL || r->comm_priv == NULL) return;
	struct PtpCommPriv *b = r->comm_priv;
	if (b->fd > 0) shutdown(b->fd, SHUT_RDWR);
	if (b->evfd > 0) shutdown(b->evfd, SHUT_RDWR);
	if (b->vidfd > 0) shutdown(b->vidfd, SHUT_RDWR);
}

int ptpip_device_close(struct PtpRuntime *r) {
	struct PtpCommPriv *b = init_comm(r);
	if (b->fd) close(b->fd);
	b->fd = 0;
	if (b->evfd) close(b->evfd);
	b->evfd = 0;
	if (b->vidfd) close(b->vidfd);
	b->vidfd = 0;
	return 0;
}

void ptpip_comm_deinit(struct PtpRuntime *r) {
	if (r->comm_priv != NULL && (r->connection_type == PTP_IP_USB || r->connection_type == PTP_IP)) {
		free(r->comm_priv);
	}
}

int ptpip_cmd_write(struct PtpRuntime *r, void *data, unsigned int size) {
	if (r->io_kill_switch) {
		ptp_verbose_log(r, "WARN: kill switch on\n");
		return PTP_IO_ERR;
	}
	struct PtpCommPriv *b = init_comm(r);
	dump_comm(data, size, b);

	int budget = app_setup_remaining_ms();
	if (!budget || (budget > 0 && wait_socket(b->fd, POLLOUT, 5000) != 1)) return PTP_CLOSED;
	int result = (int)send(b->fd, data, size, MSG_NOSIGNAL | (budget > 0 ? MSG_DONTWAIT : 0));
	if (result < 0) {
		ptp_verbose_log(r, "read(): %d\n", errno);
		if (errno == EPIPE) return PTP_CLOSED;
		return -1;
	} else {
		return result;
	}
}

int ptpip_cmd_read(struct PtpRuntime *r, void *data, unsigned int size) {
	if (r->io_kill_switch) return -1;
	struct PtpCommPriv *b = init_comm(r);
	int budget = app_setup_remaining_ms();
	if (!budget) return PTP_CLOSED;
	if (budget > 0) {
		int ready = wait_socket(b->fd, POLLIN, 5000);
		if (ready != 1) return ready;
	}
	int result = (int)recv(b->fd, data, size, budget > 0 ? MSG_DONTWAIT : 0);
	dump_comm(data, result, b);

	if (result < 0) {
		ptp_verbose_log(r, "read(): %d\n", errno);
		if (errno == EAGAIN) return 0;
		return PTP_IO_ERR;
	} else if (result == 0) {
		ptp_verbose_log(r, "Connection closed\n");
		return PTP_CLOSED;
	} else {
		if (r->report_read_progress != NULL) r->report_read_progress(r, result);
		return result;
	}
}

int ptpip_event_send(struct PtpRuntime *r, void *data, unsigned int size) {
	if (r->io_kill_switch) return -1;
	struct PtpCommPriv *b = init_comm(r);
	int result = (int)write(b->evfd, data, size);
	if (result < 0) {
		return PTP_IO_ERR;
	} else {
		return result;
	}
}

int ptpip_event_read(struct PtpRuntime *r, void *data, unsigned int size) {
	if (r->io_kill_switch) return -1;
	struct PtpCommPriv *b = init_comm(r);
	int result = (int)read(b->evfd, data, size);
	if (result < 0) {
		return PTP_IO_ERR;
	} else {
		return result;
	}
}

int ptpip_video_read(struct PtpRuntime *r, void *data, unsigned int size) {
	if (r->io_kill_switch) return -1;
	struct PtpCommPriv *b = init_comm(r);
	int result = (int)read(b->vidfd, data, size);
	if (result < 0) {
		if (errno == EAGAIN) return 0;
		return PTP_IO_ERR;
	} else if (result == 0) {
		ptp_verbose_log(r, "Connection closed\n");
		return PTP_CLOSED;
	} else {
		return result;
	}
}
