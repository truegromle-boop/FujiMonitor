static uint8_t in[64], wire[96];
static unsigned end, pos, written;
static int cancel_at = -1, focus;
static void reply(int type, int code, unsigned tid, unsigned bytes) {
    ptp_write_u32(in+end,12+bytes); ptp_write_u16(in+end+4,type);
    ptp_write_u16(in+end+6,code); ptp_write_u32(in+end+8,tid); end+=12;
    if(bytes){ptp_write_u16(in+end,1);ptp_write_u16(in+end+2,0xD02A);ptp_write_u32(in+end+4,800);end+=8;}
}
static int poll(struct pollfd *p,int n,int ms) {
    CHECK(g_cmd_in_flight && g_op_lock && ptp_lock && p->fd==COMMAND && ms<=(focus?3500:3000));
    if(p->events==POLLOUT && written==cancel_at){JNI(newPreviewToken)(&env,NULL);cancel_at=-1;}
    if(p->events==POLLIN && pos>=end){now+=ms;return 0;}
    p->revents=p->events;return 1;
}
static int send(int fd,const void *src,unsigned n,int flags) {
    if(n>3)n=3;
    if(written+n>sizeof wire)return -1;
    memcpy(wire+written,src,n);written+=n;return n;
}
static int recv(int fd,void *dst,unsigned n,int flags) {
    if(n>5)n=5;
    if(n>end-pos)n=end-pos;
    memcpy(dst,in+pos,n);pos+=n;return n;
}
static unsigned u32(int off){uint32_t v;ptp_read_u32(wire+off,&v);return v;}
static unsigned u16(int off){uint16_t v;ptp_read_u16(wire+off,&v);return v;}
int run(int i){
    monitor_connect(NULL,NULL,NULL,0);camera.camera_state=6;g_frames_ready=g_liveview_requested=1;
    if(i>=22 && i<=24){
        focus=g_cmd_in_flight=g_op_lock=ptp_lock=1;
        if(i==22)cancel_at=0;
        if(i==23)reply(3,0x2001,BASE_TID,0);
        int rc=preview_focus_once(&runtime,(struct PtpCommand){.code=0x9026,.param_length=1,.params={0x03020404}},0);
        if(i==22)CHECK(rc==PTP_CANCELLED && !written && !aborts && !runtime.operation_kill_switch);
        if(i==23)CHECK(!rc && written==16 && u16(6)==0x9026 && u32(12)==0x03020404);
        if(i==24)CHECK(rc==GAL_TIMEOUT && written==16 && aborts==1 && now==3500);
        return failure;
    }
    int code=0xd02a, size=4, v=800, op=0x1016, step_param=-1;
    switch(i){
    case 0:code=size=v=0;break;
    case 1:break;
    case 2:code=0x5005;v=0x8001;size=2;break;
    case 3:code=0xd001;v=11;size=2;break;
    case 4:code=0xd240;v=-1;size=0;op=0x902c;step_param=0;break;
    case 5:code=0x5007;v=1;size=0;op=0x902d;step_param=0;break;
    case 6:code=0x5010;v=-1;size=0;op=0x902e;step_param=0;break;
    case 7:g_movie_recording=1;break;
    case 8:g_gallery_active=1;break;
    case 9:code=0xd17c;break;
    case 10:code=0x500a;size=2;break;
    case 11:ptp_lock=1;break;
    case 12:g_abort_requested=1;break;
    case 13:size=2;break;
    case 14:case 15:case 16:case 17:break;
    case 18:cancel_lock=1;break;
    case 19:code=0x902b;size=v=0;break;
    case 20:cancel_at=0;break;
    case 21:cancel_at=3;break;
    case 25:code=0x5007;v=-1;size=0;op=0x902d;step_param=1;break;
    case 26:code=0xd240;v=1;size=0;op=0x902c;step_param=1;break;
    }
    if(i==19){reply(2,0x902b,BASE_TID,8);reply(3,0x2001,BASE_TID,0);}
    else if(code && i!=14)reply(3,i==15?0x2019:0x2001,BASE_TID,0);
    unsigned tid=BASE_TID+(code!=0);
    if(i<7 || i==16 || i==25 || i==26){reply(2,0x1015,tid+(i==16),8);reply(3,0x2001,tid,0);}
    if(i==17)reply(3,0x2001,tid,0);
    int token=JNI(newPreviewToken)(&env,NULL);
    int rc=JNI(adjustPreview)(&env,NULL,code,v,size,jpeg,token);
    CHECK(!g_op_lock && !g_cmd_in_flight && ptp_lock==(i==11));
    if(i==18){CHECK(rc==PTP_CANCELLED && !written);return failure;}
    if(i==19){CHECK(rc==8 && written==12 && u16(6)==0x902b && copied==8);return failure;}
    if(i==20){CHECK(rc==PTP_CANCELLED && !written && !aborts && !runtime.operation_kill_switch);return failure;}
    if(i==21){CHECK(rc==PREVIEW_UNVERIFIED && written==32 && u32(28)==800 && runtime.transaction==BASE_TID+1 && !aborts);return failure;}
    if(i>=7 && i<=13){CHECK(rc<0 && !written);return failure;}
    int offset=0;
    if(code){
        CHECK(u32(0)==16 && u16(4)==1 && u16(6)==op && u32(8)==BASE_TID);
        CHECK(u32(12)==(size?code:step_param));offset=16;
        if(size){CHECK(u32(16)==12+size && u16(20)==2 && u16(22)==op && u32(24)==BASE_TID);
            CHECK((size==4?u32(28):u16(28))==v);offset+=12+size;}
    }
    if(i==14){CHECK(rc==GAL_TIMEOUT && now==3000 && aborts==1 && written==offset);return failure;}
    if(i==15){CHECK(rc==-0x2019 && !aborts && written==offset);return failure;}
    CHECK(written==offset+16 && u16(offset+6)==0x1015 && u32(offset+8)==tid && u32(offset+12)==0xd212);
    if(i==16)CHECK(rc==-4007 && aborts==1);
    else if(i==17)CHECK(rc==0 && !copied && !aborts);
    else CHECK(rc==8 && copied==8 && jpeg[0]==1 && !aborts);
    return failure;
}
