# -*- coding: utf-8 -*-
"""Builds all v0.2.2 mockups into design/v0.2.2/. Usage: python build_v022.py [name ...]"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import render_v022 as V
import start_v022 as S


def save(c, name):
    img = c.finish()
    path = os.path.join(HERE, name)
    img.save(path, optimize=True)
    print("saved", name, img.size)
    return path


def main(argv):
    names = argv or ["all"]
    do_all = "all" in names
    sunset = V.B.make_sunset_scene()
    city = V.B.make_city_scene()

    jobs = [
        ("monitor_photo_landscape", lambda: V.compose_landscape(V.st_photo_land(), sunset)),
        ("monitor_photo_assist_landscape", lambda: V.compose_landscape(V.st_photo_assist_land(), sunset)),
        ("monitor_photo_fit_landscape", lambda: V.compose_landscape(V.st_photo_fit_land(), sunset)),
        ("monitor_video_idle_landscape", lambda: V.compose_landscape(V.st_video_idle_land(), city)),
        ("monitor_video_recording_landscape", lambda: V.compose_landscape(V.st_video_rec_land(), city)),
        ("monitor_countdown_landscape", lambda: V.compose_landscape(V.st_countdown_land(), sunset)),
        ("monitor_clean_landscape", lambda: V.compose_clean_landscape(sunset)),
        ("monitor_log_landscape", lambda: V.compose_log_landscape()),
        ("monitor_exit_landscape", lambda: V.compose_exit_landscape(city)),
        ("monitor_photo_portrait", lambda: V.compose_portrait(V.st_photo_port(), sunset)),
        ("monitor_video_recording_portrait", lambda: V.compose_portrait(V.st_video_rec_port(), city)),
        ("start_screen_portrait", lambda: S.compose_start_portrait()),
        ("start_screen_landscape", lambda: S.compose_start_landscape()),
    ]
    for name, fn in jobs:
        if do_all or name in names:
            save(fn(), name + ".png")


if __name__ == "__main__":
    main(sys.argv[1:])
