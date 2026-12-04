"""Việc giả chạy trong tiến trình phụ cho tests/test_toi_uu_song_song.py. Mô-đun riêng, không import app: tiến trình phụ
(spawn) chỉ phải nạp mô-đun nhỏ này để chạy chúng."""
import os
import time


def die(*args, **kwargs):
    """Tiến trình phụ chết giữa chừng (như bị OOM killer giết)."""
    os._exit(3)


def hang(*args, **kwargs):
    """Tiến trình phụ treo quá hạn của bước."""
    time.sleep(60)
