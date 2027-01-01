# Chép từ LoadMaster_AI/lmai/r3_core_kernel.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Hạt nhân Numba của lõi xếp mới (Review 3): dựng một cách xếp, dựng tiếp từ chỗ dở, beam và SA.

File này chỉ dùng numpy và numba, không biết `Problem`: `lmai/r3_core.py` mã hoá bài, gọi hạt nhân theo từng lượt ngắn
rồi đưa mọi cách xếp qua trọng tài `lmai/validate.py`. Hạt nhân KHÔNG được coi là đúng luật chỉ vì nó nói vậy.

Quy ước
  * Mọi toạ độ và kích thước là SỐ NGUYÊN int32 trên một lưới (mặc định 0,1 cm). Cộng số nguyên không phụ thuộc thứ tự
    cộng của CPU, nên kết quả giống hệt nhau giữa các lần chạy mà vẫn chạy được lệnh vector; không cần `fastmath`.
  * X = 0 ở vách trước, X tăng về cửa sau. Điểm giao được đánh hạng 0, 1, 2… theo thứ tự giao.
  * Bảng hộp `B[hàng, cột]`: mỗi cột một hộp; vật cản cố định nằm ở các cột đầu. Cột chưa dùng mang -1 ở mọi hàng nên
    không bao giờ chạm phép thử nào: các lượt quét chạy tới bội số của 32 để khỏi phải làm phần dư từng phần tử.
  * Kiện được đặt theo thứ tự ngược với lúc dỡ: điểm giao sau trước. Mỗi kiện lúc đặt phải có lối ra cửa khi các kiện đã
    đặt còn nguyên chỗ, nên dỡ ngược thứ tự đặt luôn được: trọng tài không phải lần tìm.
"""
from __future__ import annotations

import math
from collections import namedtuple

import numba
import numpy as np
from numba import njit

# Bật kiểm biên (NUMBA_BOUNDSCHECK=1) thì không dùng bản dịch cất sẵn: bản cất không ghi nhận biến này.
_CHECKED = bool(numba.config.BOUNDSCHECK)


def _cache_ok():
    """Numba báo lỗi khi không có chỗ ghi bản dịch (thư mục chỉ đọc); khi đó dịch lại mỗi tiến trình."""
    try:
        @njit(cache=True)
        def _probe(a):
            return a
        return _probe is not None
    except RuntimeError:
        return False


CACHED = (not _CHECKED) and _cache_ok()


def _jit(fn):
    return njit(nogil=True, cache=CACHED, error_model="numpy", _nrt=False)(fn)


# ------------------------------------------------------------------ hằng số
X1, X2, Y1, Y2, Z1, Z2, NC, ZB = range(8)      # hàng của bảng hộp; NC = 1: không cho gì tựa lên; ZB: đáy của KIỆN (vật cản: -1)
# đếm: hộp, ô điểm đã dùng, điểm còn sống, ô trống, cặp đỡ, kiện, mút x, điểm giao sớm nhất, số dòng sổ sinh điểm, sổ đã đầy
NB, NP, NO, NF, NS, NPK, MAXX, LOW, NL, FULL = range(10)
KG, VOL, FX, FZ = range(4)                     # tổng khối lượng, tổng thể tích, hệ số x và z của điểm số một điểm đặt
W_XEND, W_Z, W_ZTOP, W_TOUCH, W_VOL, W_X, W_QUEUE, W_ROT, W_FLUSH = range(9)
KNOBS = 9   # chín trọng số của một lượt dựng

I0 = np.int32(0)
I1 = np.int32(1)
INF = 1e18
PAD = 32                   # số cột đệm: đủ một vòng lệnh vector
NO_LIMIT = 1e17            # sức chịu coi như không giới hạn
NO_ROOM = 10               # hết chỗ ghi trong mảng cấp sẵn; không phải luật cứng (chín luật mang số 1..9)
NOISE = 1e-9               # cm; lớn hơn sai số làm tròn của số thực, nhỏ hơn nhiều so với sai số của trọng tài
LEVEL = 1.5e-4             # cm; ngang mặt trên vật cản: rộng hơn sai số 1e-4 của trọng tài, hẹp hơn hai ô của lưới mịn nhất

# Bài đã mã hoá. Mảng chỉ đọc.
Prob = namedtuple("Prob", (
    "n L W zt dy0 dy1 "           # số kiện; dài, rộng, chiều cao dùng được (thấp hơn của thùng và cửa); mép trái, phải của cửa
    "tz near sh "                 # sai số chạm mặt theo lưới; khoảng coi là sát hông; số bit dịch khi nhân diện tích
    "payload vol_all "            # tải trọng, tổng thể tích hàng
    "nrot dims dmin need inv "    # số hướng; dài rộng cao; cạnh nhỏ nhất theo từng trục; diện tích tựa tối thiểu; 1 / diện tích năm mặt
    "weight cap nostack stop vol sig "
    "obs obs_nc "                 # vật cản (6 cột toạ độ) và cờ không chịu tải
    "scale size solid "           # số ô lưới trong 1 cm; cạnh thật (cm) theo từng hướng; sáu mặt thật của từng vật cản
    "end roof door ya yb"))       # cm: dài và cao của thùng, cao của cửa, hai mép cửa; làm tròn đúng như trọng tài

# Trạng thái dựng dở. Mọi mảng cấp sẵn, không cấp phát trong lúc chạy.
State = namedtuple("State", (
    "B bid brot rec cap "         # hộp: toạ độ, mã kiện (-1: vật cản), hướng, tải đang nhận, sức chịu
    "sp sj sf "                   # cặp đỡ: vị trí đầu của từng hộp, hộp đỡ, phần tải truyền xuống
    "px py pz pa ex ey ez "       # điểm đặt: toạ độ, phía (1: `y` là mép phải), độ trống theo x, y, z
    "pf order free log cand "     # điểm số; điểm còn sống xếp tăng dần theo điểm số; ô trống; sổ sinh điểm; nháp
    "placed cnt tot "
    "dl tj ta queue stuck "       # vùng nháp
    "halt"))                      # cờ dừng: khác 0 thì thôi đặt thêm kiện; lớp Python bật nó khi hết giờ


# ------------------------------------------------------------------ bốn lượt quét (chạy bằng lệnh vector)
@_jit
def reach(B, m, ya, yb, za, zb):
    """Mút x lớn nhất của các hộp chạm khung y–z này. Kiện đặt từ đó trở ra kéo thẳng ra cửa được và không chồng hộp nào."""
    xs = I0
    for i in range(m):
        c = (B[2, i] < yb) & (B[3, i] > ya) & (B[4, i] < zb) & (B[5, i] > za)
        v = B[1, i] if c else I0
        xs = max(xs, v)
    return xs


@_jit
def hit(B, m, xa, xb, ya, yb, za, zb):
    """Hộp này có chồng lên hộp nào đã đặt không."""
    h = False
    for i in range(m):
        h |= (B[0, i] < xb) & (B[1, i] > xa) & (B[2, i] < yb) & (B[3, i] > ya) & (B[4, i] < zb) & (B[5, i] > za)
    return h


@_jit
def support(B, m, xa, xb, ya, yb, zlo, zhi, sh):
    """Diện tích tựa ở cao độ z (đã dịch `sh` bit mỗi cạnh) và cờ "có chạm thứ không cho đè lên".

    Mặt trên của các hộp không chồng nhau ở cùng cao độ nên tổng diện tích bằng hợp diện tích.
    """
    s = I0
    bad = I0
    for i in range(m):
        ox = np.int32(min(B[1, i], xb) - max(B[0, i], xa))
        oy = np.int32(min(B[3, i], yb) - max(B[2, i], ya))
        c = (ox > I0) & (oy > I0) & (B[5, i] >= zlo) & (B[5, i] <= zhi)
        s = np.int32(s + (np.int32(np.int32(ox >> sh) * np.int32(oy >> sh)) if c else I0))
        bad |= B[6, i] if c else I0
    return s, bad


@_jit
def sides(B, m, xa, xb, ya, yb, za, zb, near, tz, sh):
    """Diện tích áp sát bốn mặt bên (để chấm điểm) và cờ "nóc kiện mới chạm đáy một kiện đã đặt"."""
    s = I0
    even = I0
    bad = False
    for i in range(m):
        ox = np.int32(min(B[1, i], xb) - max(B[0, i], xa))
        oy = np.int32(min(B[3, i], yb) - max(B[2, i], ya))
        oz = np.int32(min(B[5, i], zb) - max(B[4, i], za))
        px = ox > I0
        py = oy > I0
        pz = oz > I0
        tx = (np.int32(abs(np.int32(B[1, i] - xa))) < near) | (np.int32(abs(np.int32(B[0, i] - xb))) < near)
        ty = (np.int32(abs(np.int32(B[3, i] - ya))) < near) | (np.int32(abs(np.int32(B[2, i] - yb))) < near)
        a = np.int32(np.int32(oy >> sh) * np.int32(oz >> sh)) if (py & pz & tx) else I0
        b = np.int32(np.int32(ox >> sh) * np.int32(oz >> sh)) if (px & pz & ty) else I0
        s = np.int32(s + a + b)
        even = np.int32(even + (np.int32(a + b) if np.int32(abs(np.int32(B[5, i] - zb))) <= tz else I0))
        even = np.int32(even + (b if np.int32(abs(np.int32(B[1, i] - xb))) <= tz else I0))
        bad |= px & py & (np.int32(abs(np.int32(B[7, i] - zb))) <= tz)
    return s, even, bad


# ------------------------------------------------------------------ luật cần tính chính xác (hiếm khi gọi)
@_jit
def rest_area(B, i, xa, xb, ya, yb, zlo, zhi):
    """Diện tích hộp `i` đỡ cho mặt đáy này; 0 nếu mặt trên của nó không ở đúng độ cao hoặc không nằm dưới."""
    if B[5, i] < zlo or B[5, i] > zhi:
        return 0.0
    ox = min(B[1, i], xb) - max(B[0, i], xa)
    oy = min(B[3, i], yb) - max(B[2, i], ya)
    return float(ox) * float(oy) if ox > 0 and oy > 0 else 0.0


@_jit
def contacts(S, nb, xa, xb, ya, yb, zlo, zhi):
    """Ghi các hộp đang đỡ kiện này vào `S.tj`, `S.ta`. Trả số hộp, tổng diện tích, và số vật cản trong đó."""
    B = S.B
    k = 0
    tot = 0.0
    nobs = 0
    for i in range(nb):
        a = rest_area(B, i, xa, xb, ya, yb, zlo, zhi)
        if a > 0:
            S.tj[k] = i
            S.ta[k] = a
            tot += a
            k += 1
            nobs += S.bid[i] < 0
    return k, tot, nobs


@_jit
def no_room(S, nb, xa, xb, ya, yb, z, tz):
    """Thêm một kiện có đáy ở đây thì bảng hộp hoặc bảng cặp đỡ có tràn không. Chỉ đọc: không đụng cả vùng nháp.

    Mỗi hộp đỡ nhiều nhất một cặp, nên bài thường dừng ở phép so đầu; chỉ khi bảng sắp đầy mới phải đếm.
    """
    if nb >= S.bid.shape[0]:
        return True
    spare = S.sj.shape[0] - S.cnt[NS]
    if z <= 0 or nb <= spare:
        return False
    k = 0
    for i in range(nb):
        k += rest_area(S.B, i, xa, xb, ya, yb, z - tz, z + tz) > 0
    return k > spare


@_jit
def union_area(S, k, xa, xb, ya, yb):
    """Hợp diện tích của `k` vùng tựa trong `S.tj`: cần khi vật cản có thể chồng nhau (tổng đếm hai lần phần chồng)."""
    B = S.B
    total = 0.0
    lo = xa
    while lo < xb:                         # quét theo từng dải x giữa hai mép liền nhau
        hi = xb
        for q in range(k):
            for e in (B[0, S.tj[q]], B[1, S.tj[q]]):
                if lo < e < hi:
                    hi = e
        y = ya
        cover = 0
        while y < yb:                      # trong dải: cộng các đoạn y được phủ
            top = y
            nxt = yb
            for q in range(k):
                j = S.tj[q]
                if B[0, j] <= lo and B[1, j] >= hi:
                    if B[2, j] <= y < B[3, j]:
                        top = max(top, min(B[3, j], yb))
                    elif B[2, j] > y:
                        nxt = min(nxt, B[2, j])
            if top > y:
                cover += top - y
                y = top
            else:
                y = nxt
        total += float(cover) * float(hi - lo)
        lo = hi
    return total


@_jit
def push_load(S, k, tot, weight, commit):
    """Truyền `weight` kg xuống `k` hộp đỡ trong `S.tj` theo diện tích, rồi xuống tiếp từng tầng.

    `commit=False`: chỉ thử, trả False nếu có kiện quá sức chịu. `commit=True`: cộng thật vào `S.rec`.
    Hộp đỡ luôn có số cột nhỏ hơn hộp được đỡ, nên đi ngược một lượt là đủ.
    """
    dl = S.dl
    top = -1
    left = 0
    for q in range(k):
        j = S.tj[q]
        dl[j] += weight * S.ta[q] / tot
        top = max(top, j)
        left += 1
    ok = True
    j = top
    while left > 0:
        d = dl[j]
        if d != 0.0:
            left -= 1
            dl[j] = 0.0
            if commit:
                S.rec[j] += d
            elif S.rec[j] + d > S.cap[j]:
                ok = False
            for e in range(S.sp[j], S.sp[j + 1]):
                t = S.sj[e]
                if dl[t] == 0.0:
                    left += 1
                dl[t] += d * S.sf[e]
        j -= 1
        if j < 0:
            break
    return ok


# Trọng tài so kiện với vật cản bằng `> 0`, không có sai số: hai mặt chỉ chạm nhau trên lưới vẫn có thể thành lấn 1e-14 cm
# sau phép cộng số thực. Năm hàm dưới tính bằng số thực, cùng thứ tự phép tính với `validate.py`.
@_jit
def bumps(P, xa, xb, ya, yb, za, zb, tol):
    """Khối này có lấn vật cản nào quá `tol` cm theo cả ba trục không."""
    a = P.solid
    for o in range(a.shape[0]):
        if min(xb, a[o, 1]) - max(xa, a[o, 0]) > tol and min(yb, a[o, 3]) - max(ya, a[o, 2]) > tol and min(zb, a[o, 5]) - max(za, a[o, 4]) > tol:
            return True
    return False


@_jit
def clashes(P, x, y, z, l, w, h):
    """Kiện đứng ở đây có lấn vật cản, hay tựa lên vật cản không chịu tải không."""
    if bumps(P, x, x + l, y, y + w, z, z + h, 0.0):
        return True
    a = P.solid
    for o in range(a.shape[0]):
        if P.obs_nc[o] and abs(z - a[o, 5]) <= LEVEL and min(x + l, a[o, 1]) - max(x, a[o, 0]) > 0.0 and min(y + w, a[o, 3]) - max(y, a[o, 2]) > 0.0:
            return True
    return False


@_jit
def swept(P, x, y, z, u, v, t, l, w, h, tol):
    """Kiện đi thẳng từ (x, y, z) tới (u, v, t) có lấn vật cản nào không. Mép xa tính vòng qua độ dài, như trọng tài."""
    xa = min(x, u)
    ya = min(y, v)
    za = min(z, t)
    return bumps(P, xa, xa + (max(x, u) + l - xa), ya, ya + (max(y, v) + w - ya), za, za + (max(z, t) + h - za), tol)


@_jit
def exits(P, x, y, z, l, w, h, tol):
    """Những lối ra không vướng vật cản, cộng lại: 1 = ngang rồi kéo ra; 2 = ngang, nhấc, kéo ra; 4 = nhấc, ngang, kéo ra."""
    v = min(max(y, P.ya), P.yb - w)
    t = min(P.door - h, P.roof - h)
    ways = 0
    beside = not swept(P, x, y, z, x, v, z, l, w, h, tol)
    if beside and not swept(P, x, v, z, P.end, v, z, l, w, h, tol):
        ways = 1
    if t > z and not swept(P, x, v, t, P.end, v, t, l, w, h, tol):
        if beside and not swept(P, x, v, z, x, v, t, l, w, h, tol):
            ways += 2
        if not swept(P, x, y, z, x, y, t, l, w, h, tol) and not swept(P, x, y, t, x, v, t, l, w, h, tol):
            ways += 4
    return ways


@_jit
def true_spot(P, pk, r, x, y, z):
    """Toạ độ thật (cm) để ghi ra cho một chỗ trên lưới, kèm các lối ra còn dùng được ở đó (`exits`; -1: đứng đó đã phạm vật cản).

    Mặt kiện chạm mặt vật cản mà phép cộng hoá ra lấn thì thử nhích một phần tỷ cm theo từng trục; nhích kiểu nào cũng lấn
    (kiện nằm khít giữa hai mặt) thì mất lối đó, vì trọng tài cũng sẽ không nhận. Kết quả chỉ phụ thuộc bài và chỗ đặt, nên
    lúc xếp và lúc ghi ra (`settle`) luôn được cùng một toạ độ.
    """
    l = P.size[pk, r, 0]
    w = P.size[pk, r, 1]
    h = P.size[pk, r, 2]
    v = min(max(y, P.ya), P.yb - w)
    top = max(z + h, min(P.door, P.roof))
    if not bumps(P, x - NOISE, P.end + l, min(y, v) - NOISE, max(y, v) + w + NOISE, z - LEVEL, top + NOISE, 0.0):
        return x, y, z, 7                  # không vật cản nào ở gần chỗ đứng hay đường ra
    want = exits(P, x, y, z, l, w, h, NOISE)
    bx = x
    by = y
    bz = z
    best = most = -1
    for c in range(27):
        fx = x + NOISE * (0, -1, 1)[c // 9]
        fy = y + NOISE * (0, -1, 1)[c % 3]
        fz = z + NOISE * (0, -1, 1)[c // 3 % 3]
        if clashes(P, fx, fy, fz, l, w, h):
            continue
        ways = exits(P, fx, fy, fz, l, w, h, 0.0)
        some = (ways & 1) + (ways >> 1 & 1) + (ways >> 2)
        if ways == want:
            return fx, fy, fz, ways
        if some > most:
            most = some
            best = ways
            bx = fx
            by = fy
            bz = fz
    return bx, by, bz, best


@_jit
def settle(P, rows, out):
    """Ghi vào `out` toạ độ thật (cm) của từng dòng (kiện, hướng, x, y, z)."""
    for i in range(rows.shape[0]):
        x, y, z, _ = true_spot(P, rows[i, 0], rows[i, 1], rows[i, 2] / P.scale, rows[i, 3] / P.scale, rows[i, 4] / P.scale)
        out[i, 0] = x
        out[i, 1] = y
        out[i, 2] = z


@_jit
def side_route(P, S, m, x, y, z, l, w, h, ways):
    """Lối ra khi không kéo thẳng được: dời ngang ở chỗ cũ hoặc nhấc lên sát trần cửa, rồi kéo thẳng ra.
    `ways`: các lối không vướng vật cản theo `exits`; ở đây xét thêm các kiện đang có."""
    B = S.B
    ty = min(max(y, P.dy0), P.dy1 - w)
    ya = np.int32(min(y, ty))
    yb = np.int32(max(y, ty) + w)
    ta = np.int32(ty)
    tb = np.int32(ty + w)
    xa = np.int32(x)
    xb = np.int32(x + l)
    L = np.int32(P.L)
    za = np.int32(z)
    zb = np.int32(z + h)
    if ways & 1 and not hit(B, m, xa, L, ta, tb, za, zb) and not hit(B, m, xa, xb, ya, yb, za, zb):
        return True
    lift = P.zt - h
    if lift <= z or not ways & 6:
        return False
    zc = np.int32(lift)
    zt = np.int32(P.zt)
    if hit(B, m, xa, L, ta, tb, zc, zt):
        return False
    if ways & 2 and not hit(B, m, xa, xb, ya, yb, za, zb) and not hit(B, m, xa, xb, ta, tb, za, zt):    # ngang rồi nhấc
        return True
    return ways & 4 != 0 and not hit(B, m, xa, xb, np.int32(y), np.int32(y + w), za, zt) and not hit(B, m, xa, xb, ya, yb, zc, zt)


# ------------------------------------------------------------------ điểm đặt
@_jit
def drop_to(B, m, x, cy, z):
    """Mặt trên cao nhất không quá `z` ở ngay dưới ô (x, cy)."""
    t = I0
    for i in range(m):
        c = (B[0, i] <= x) & (B[1, i] > x) & (B[2, i] <= cy) & (B[3, i] > cy) & (B[5, i] <= z)
        v = B[5, i] if c else I0
        t = max(t, v)
    return t


@_jit
def slide_to(B, m, x, cy, z):
    """Mút x lớn nhất không quá `x` của các hộp nằm trên đường trượt về vách trước tại ô (cy, z)."""
    t = I0
    for i in range(m):
        c = (B[4, i] <= z) & (B[5, i] > z) & (B[2, i] <= cy) & (B[3, i] > cy) & (B[1, i] <= x)
        v = B[1, i] if c else I0
        t = max(t, v)
    return t


@_jit
def extents(B, m, x, y, z, a, L, W, zt):
    """Độ trống tính từ góc đặt: dọc về phía cửa, ngang về phía kiện sẽ nằm, thẳng lên. Âm: góc đang nằm trong một hộp."""
    fx = np.int32(L - x)
    fy = np.int32(y if a else W - y)
    fz = np.int32(zt - z)
    cy = np.int32(y - a)
    far = np.int32(1 << 30)
    for i in range(m):
        inx = (B[0, i] <= x) & (B[1, i] > x)
        iny = (B[2, i] <= cy) & (B[3, i] > cy)
        inz = (B[4, i] <= z) & (B[5, i] > z)
        dx = np.int32(B[0, i] - x) if (iny & inz & (B[1, i] > x)) else far
        dz = np.int32(B[4, i] - z) if (inx & iny & (B[5, i] > z)) else far
        ahead = (B[2, i] <= cy) if a else (B[3, i] > cy)
        dy = np.int32(y - B[3, i] if a else B[2, i] - y) if (inx & inz & ahead) else far
        fx = min(fx, dx)
        fy = min(fy, dy)
        fz = min(fz, dz)
    return fx, fy, fz


@_jit
def write_log(S, p):
    """Ghi điểm `p` vào sổ: chỗ này vừa có thêm khả năng, kiện đang kẹt phải xét lại."""
    n = S.cnt[NL]
    if n < S.log.shape[0]:
        S.log[n] = p
        S.cnt[NL] = n + 1
    else:
        S.cnt[FULL] = 1


@_jit
def put_point(P, S, m, x, y, z, a):
    """Thêm một điểm đặt vào danh sách xếp theo điểm số. Trùng, hoặc hẹp hơn kiện nhỏ nhất, thì thôi."""
    fx, fy, fz = extents(S.B, m, x, y, z, a, P.L, P.W, P.zt)
    if fx < P.dmin[0] or fy < P.dmin[1] or fz < P.dmin[2]:
        return
    f = S.tot[FX] * x + S.tot[FZ] * z
    order = S.order
    pf = S.pf
    no = S.cnt[NO]
    lo = 0
    hi = no
    while lo < hi:
        mid = (lo + hi) >> 1
        if pf[order[mid]] < f:
            lo = mid + 1
        else:
            hi = mid
    while lo < no and pf[order[lo]] == f:
        p = order[lo]
        if S.px[p] == x and S.py[p] == y and S.pz[p] == z and S.pa[p] == a:
            return
        lo += 1
    if S.cnt[NF] > 0:
        S.cnt[NF] -= 1
        p = S.free[S.cnt[NF]]
    elif S.cnt[NP] < S.px.shape[0]:
        p = np.int32(S.cnt[NP])
        S.cnt[NP] += 1
    else:
        return
    S.px[p] = x
    S.py[p] = y
    S.pz[p] = z
    S.pa[p] = a
    S.ex[p] = fx
    S.ey[p] = fy
    S.ez[p] = fz
    S.pf[p] = f
    for j in range(no, lo, -1):
        order[j] = order[j - 1]
    order[lo] = p
    S.cnt[NO] = no + 1
    write_log(S, p)


@_jit
def add_corner(P, S, m, x, y, z, a, unit):
    """Một góc mới và các hình chiếu của nó: rơi xuống mặt đỡ, trượt về vách trước. `a` = 1: `y` là mép phải của kiện."""
    if x > P.L - unit or z > P.zt - unit or (y < unit if a else y > P.W - unit):
        return
    B = S.B
    cy = np.int32(y - a)
    put_point(P, S, m, x, y, z, a)
    z2 = np.int32(drop_to(B, m, x, cy, z))
    if z2 != z:
        put_point(P, S, m, x, y, z2, a)
    x2 = np.int32(slide_to(B, m, x, cy, z))
    if x2 != x:
        put_point(P, S, m, x2, y, z, a)
    if z2 != z:
        put_point(P, S, m, np.int32(slide_to(B, m, x, cy, z2)), y, z2, a)
    if x2 != x:
        put_point(P, S, m, x2, y, np.int32(drop_to(B, m, x2, cy, z)), a)


@_jit
def add_corners(P, S, i, unit):
    """Sáu góc của hộp ở cột `i`."""
    B = S.B
    m = (S.cnt[NB] + PAD - 1) & ~(PAD - 1)
    x1 = B[0, i]
    x2 = B[1, i]
    y1 = B[2, i]
    y2 = B[3, i]
    z1 = B[4, i]
    z2 = B[5, i]
    add_corner(P, S, m, x2, y1, z1, I0, unit)
    add_corner(P, S, m, x1, y2, z1, I0, unit)
    add_corner(P, S, m, x1, y1, z2, I0, unit)
    add_corner(P, S, m, x2, y2, z1, I1, unit)
    add_corner(P, S, m, x1, y1, z1, I1, unit)
    add_corner(P, S, m, x1, y2, z2, I1, unit)


@_jit
def shrink(px, py, pz, pa, ex, ey, ez, n, xa, xb, ya, yb, za, zb):
    """Hộp mới làm hẹp độ trống của các điểm đặt nhìn thấy nó."""
    far = np.int32(1 << 30)
    for p in range(n):
        x = px[p]
        z = pz[p]
        cy = np.int32(py[p] - pa[p])
        inx = (xa <= x) & (xb > x)
        iny = (ya <= cy) & (yb > cy)
        inz = (za <= z) & (zb > z)
        dx = np.int32(xa - x) if (iny & inz & (xb > x)) else far
        dz = np.int32(za - z) if (inx & iny & (zb > z)) else far
        right = np.int32(ya - py[p]) if (inx & inz & (yb > cy)) else far
        left = np.int32(py[p] - yb) if (inx & inz & (ya <= cy)) else far
        ex[p] = min(ex[p], dx)
        ey[p] = min(ey[p], left if pa[p] == I1 else right)
        ez[p] = min(ez[p], dz)


@_jit
def update_points(P, S, xa, xb, ya, yb, za, zb):
    """Sau khi đặt hộp mới: bỏ điểm không còn đủ chỗ cho kiện nhỏ nhất; điểm ngang mặt nóc hộp mới có thêm mặt đỡ nên ghi sổ."""
    shrink(S.px, S.py, S.pz, S.pa, S.ex, S.ey, S.ez, S.cnt[NP], xa, xb, ya, yb, za, zb)
    k = 0
    for i in range(S.cnt[NO]):
        p = S.order[i]
        if S.ex[p] < P.dmin[0] or S.ey[p] < P.dmin[1] or S.ez[p] < P.dmin[2]:
            S.ex[p] = -1
            S.free[S.cnt[NF]] = p
            S.cnt[NF] += 1
            continue
        S.order[k] = p
        k += 1
        if abs(S.pz[p] - zb) <= P.tz and S.px[p] < xb and (S.py[p] > ya if S.pa[p] else S.py[p] < yb):
            write_log(S, p)
    S.cnt[NO] = k


# ------------------------------------------------------------------ trạng thái
@_jit
def reset(P, S, g):
    """Thùng rỗng: chỉ còn vật cản và hai góc sát vách trước. `g` là chín trọng số, quyết định thứ tự xét điểm đặt."""
    B = S.B
    used = min((S.cnt[NB] + PAD - 1) & ~(PAD - 1), B.shape[1])
    for r in range(8):
        for i in range(used):
            B[r, i] = -1
    S.cnt[:] = 0
    S.cnt[LOW] = 1 << 30
    S.tot[:] = 0.0
    S.tot[FX] = (g[W_XEND] + g[W_X]) / P.L
    S.tot[FZ] = (g[W_Z] + g[W_ZTOP]) / P.zt
    S.placed[:] = 0
    S.sp[0] = 0
    nobs = P.obs.shape[0]
    for i in range(nobs):
        for r in range(6):
            B[r, i] = P.obs[i, r]
        B[6, i] = P.obs_nc[i]
        B[7, i] = -1
        S.bid[i] = -1
        S.brot[i] = 0
        S.rec[i] = 0.0
        S.cap[i] = INF
        S.sp[i + 1] = 0
    S.cnt[NB] = nobs
    m = (nobs + PAD - 1) & ~(PAD - 1)
    put_point(P, S, m, I0, I0, I0, I0)
    put_point(P, S, m, I0, np.int32(P.W), I0, I1)
    for i in range(nobs):
        add_corners(P, S, i, P.near * 2)


@_jit
def place(P, S, pk, r, x, y, z):
    """Đặt kiện `pk` theo hướng `r` với góc nhỏ nhất (x, y, z). Người gọi đã kiểm luật.

    Trả 0; hết chỗ ghi thì trả `NO_ROOM` và không đổi gì cả. Người gọi phải xem mã trả về.
    """
    B = S.B
    i = S.cnt[NB]
    l = P.dims[pk, r, 0]
    w = P.dims[pk, r, 1]
    h = P.dims[pk, r, 2]
    if no_room(S, i, x, x + l, y, y + w, z, P.tz):
        return NO_ROOM
    ns = S.cnt[NS]
    if z > 0:
        k, tot, _ = contacts(S, i, x, x + l, y, y + w, z - P.tz, z + P.tz)
        if P.weight[pk] > 0:
            push_load(S, k, tot, P.weight[pk], True)
        for q in range(k):
            S.sj[ns + q] = S.tj[q]
            S.sf[ns + q] = S.ta[q] / tot
        ns += k
    S.cnt[NS] = ns
    S.sp[i + 1] = ns
    B[0, i] = x
    B[1, i] = x + l
    B[2, i] = y
    B[3, i] = y + w
    B[4, i] = z
    B[5, i] = z + h
    B[6, i] = P.nostack[pk]
    B[7, i] = z
    S.bid[i] = pk
    S.brot[i] = r
    S.rec[i] = 0.0
    S.cap[i] = P.cap[pk]
    S.placed[pk] = i + 1
    S.cnt[NB] = i + 1
    S.cnt[NPK] += 1
    S.cnt[MAXX] = max(S.cnt[MAXX], x + l)
    S.cnt[LOW] = min(S.cnt[LOW], P.stop[pk])
    S.tot[KG] += P.weight[pk]
    S.tot[VOL] += P.vol[pk]
    update_points(P, S, B[0, i], B[1, i], B[2, i], B[3, i], B[4, i], B[5, i])
    add_corners(P, S, i, P.near * 2)
    return 0


@_jit
def spot_ok(P, S, pk, r, x, y, z):
    """Mọi luật cứng cho một chỗ đặt, không chấm điểm. Trả 0 nếu được, không thì số của luật đầu tiên không đạt.
    Đạt đủ chín luật mà không còn chỗ ghi thì trả `NO_ROOM`."""
    B = S.B
    nb = S.cnt[NB]
    m = (nb + PAD - 1) & ~(PAD - 1)
    l = P.dims[pk, r, 0]
    w = P.dims[pk, r, 1]
    h = P.dims[pk, r, 2]
    if x < 0 or y < 0 or z < 0 or x + l > P.L or y + w > P.W or z + h > P.zt:
        return 1
    if S.tot[KG] + P.weight[pk] > P.payload:
        return 2
    xa = np.int32(x)
    xb = np.int32(x + l)
    ya = np.int32(y)
    yb = np.int32(y + w)
    za = np.int32(z)
    zb = np.int32(z + h)
    if hit(B, m, xa, xb, ya, yb, za, zb):
        return 3
    if z > 0:
        k, tot, nobs = contacts(S, nb, x, x + l, y, y + w, z - P.tz, z + P.tz)
        for q in range(k):
            if B[6, S.tj[q]]:
                return 4
        area = union_area(S, k, x, x + l, y, y + w) if nobs > 1 else tot
        if area < P.need[pk, r]:
            return 5
        if P.weight[pk] > 0 and not push_load(S, k, tot, P.weight[pk], False):
            return 6
    _, _, under = sides(B, m, xa, xb, ya, yb, za, zb, np.int32(P.near), np.int32(P.tz), np.int32(P.sh))
    if under:
        return 7
    if P.stop[pk] > S.cnt[LOW]:
        return 8
    ways = true_spot(P, pk, r, x / P.scale, y / P.scale, z / P.scale)[3] if P.obs.shape[0] else 7
    if ways < 0:
        return 3
    ty = min(max(y, P.dy0), P.dy1 - w)
    straight = ways & 1 != 0 and x >= reach(B, m, np.int32(min(y, ty)), np.int32(max(y, ty) + w), za, zb)
    if not straight and not side_route(P, S, m, x, y, z, l, w, h, ways):
        return 9
    return NO_ROOM if no_room(S, nb, x, x + l, y, y + w, z, P.tz) else 0


@_jit
def best_spot(P, S, pk, r, pre, g, since, lim, found):
    """Chỗ đặt điểm thấp nhất của kiện `pk` theo hướng `r`, trong các điểm ghi vào sổ từ dòng `since` (âm: mọi điểm).

    `pre`: phần điểm không phụ thuộc chỗ đặt; `g`: các trọng số; `lim`: điểm phải vượt qua; `found`: kiện này đã có
    chỗ hợp lệ hay chưa (chưa có thì vẫn tìm cho ra một chỗ dù điểm kém, để biết kiện còn vào được).
    Trả (điểm, x, y, z, đã có chỗ). Điểm đặt xếp tăng dần theo điểm số nên gặp điểm quá kém là dừng.
    """
    B = S.B
    nb = S.cnt[NB]
    m = (nb + PAD - 1) & ~(PAD - 1)
    l = P.dims[pk, r, 0]
    w = P.dims[pk, r, 1]
    h = P.dims[pk, r, 2]
    inv = P.inv[pk, r]
    need = P.need[pk, r]
    near = np.int32(P.near)
    tz = np.int32(P.tz)
    sh = np.int32(P.sh)
    unit = float(1 << (2 * P.sh))
    base_area = float(l) * float(w)
    front = float(w) * float(h)
    flank = float(l) * float(h)
    # Kéo thẳng được thì mặt sau không áp vào đâu: phần áp sát cao nhất là mọi mặt trừ mặt sau và mặt trên.
    touch = g[W_TOUCH]
    flush = g[W_FLUSH]
    gain = (touch * (base_area + front + 2.0 * flank) + flush * (front + 4.0 * flank)) * inv
    bx = by = bz = -1
    ymax = P.dy1 - w
    whole = since < 0 or S.cnt[FULL] or S.cnt[NL] - since > S.cnt[NO]      # xét mọi điểm, hay chỉ phần mới trong sổ
    ids = S.order if whole else S.log
    t = 0 if whole else since
    end = S.cnt[NO] if whole else S.cnt[NL]
    cand = S.cand
    q = k = 0
    while True:
        if q == k:
            # Lọc từng nhóm điểm bằng độ trống: phép so rẻ, loại phần lớn chỗ chồng hộp.
            if t >= end or (whole and found and pre + S.pf[ids[t]] - gain >= lim):
                break
            q = k = 0
            stop = min(t + PAD, end)
            for j in range(t, stop):
                p = ids[j]
                cand[k] = p
                k += (S.ex[p] >= l) & (S.ey[p] >= w) & (S.ez[p] >= h)
            t = stop
            continue
        p = cand[q]
        q += 1
        base = pre + S.pf[p]
        if found and base - gain >= lim:
            continue
        x = S.px[p]
        z = S.pz[p]
        y = S.py[p] - w if S.pa[p] else S.py[p]
        ty = min(max(y, P.dy0), ymax)
        xa = np.int32(x)
        xb = np.int32(x + l)
        ya = np.int32(y)
        yb = np.int32(y + w)
        za = np.int32(z)
        zb = np.int32(z + h)
        straight = S.ex[p] == P.L - x and x >= reach(B, m, np.int32(min(y, ty)), np.int32(max(y, ty) + w), za, zb)
        if not straight and hit(B, m, xa, xb, ya, yb, za, zb):
            continue
        area = base_area
        if z > 0:
            s, bad = support(B, m, xa, xb, ya, yb, np.int32(z - P.tz), np.int32(z + P.tz), sh)
            if bad:
                continue
            area = float(s) * unit
            if P.sh or P.obs.shape[0] > 1:          # lưới mịn hoặc có vật cản: tính lại cho đúng
                c, tot, nobs = contacts(S, nb, x, x + l, y, y + w, z - P.tz, z + P.tz)
                area = union_area(S, c, x, x + l, y, y + w) if nobs > 1 else tot
            if area < need:
                continue
        side, even, under = sides(B, m, xa, xb, ya, yb, za, zb, near, tz, sh)
        if under:
            continue
        snug = float(side) * unit + area
        if x == 0:
            snug += front
        if y == 0:
            snug += flank
        if y + w == P.W:
            snug += flank
        sc = base - (touch * snug + flush * float(even) * unit) * inv
        if found and sc >= lim:
            continue
        if z > 0 and P.weight[pk] > 0:
            c, tot, _ = contacts(S, nb, x, x + l, y, y + w, z - P.tz, z + P.tz)
            if not push_load(S, c, tot, P.weight[pk], False):
                continue
        ways = true_spot(P, pk, r, x / P.scale, y / P.scale, z / P.scale)[3] if P.obs.shape[0] else 7
        if ways <= 0 or not (straight and ways & 1) and not side_route(P, S, m, x, y, z, l, w, h, ways):
            continue
        if no_room(S, nb, x, x + l, y, y + w, z, P.tz):
            continue
        found = True
        if sc < lim:
            lim = sc
            bx = x
            by = y
            bz = z
    return lim, bx, by, bz, found


# ------------------------------------------------------------------ dựng tiếp tới khi không kiện nào vào thêm được
@_jit
def fill_group(P, S, g, rots, buf, nq):
    """Xếp các kiện của một điểm giao đang nằm trong `S.queue[:nq]`; mỗi bước chọn chỗ tốt nhất trong `buf` kiện đầu còn vào được."""
    q = S.queue
    stuck = S.stuck
    for k in range(nq):
        stuck[k] = -1
    zt = float(P.zt)
    while nq > 0 and S.halt[0] == 0:
        best = INF
        bk = -1
        br = bx = by = bz = 0
        seen = 0
        k = 0
        while k < nq and seen < buf:
            pk = q[k]
            if (stuck[k] == S.cnt[NL] and not S.cnt[FULL]) or S.tot[KG] + P.weight[pk] > P.payload:
                k += 1
                continue
            found = False
            want = rots[pk]
            for r in range(P.nrot[pk]):
                pre = (g[W_XEND] * P.dims[pk, r, 0] / P.L + g[W_ZTOP] * P.dims[pk, r, 2] / zt
                       - g[W_VOL] * P.vol[pk] + g[W_QUEUE] * k * 0.02
                       + (g[W_ROT] if want >= 0 and want != r else 0.0))
                sc, x, y, z, found = best_spot(P, S, pk, r, pre, g, stuck[k], best, found)
                if x >= 0:
                    best = sc
                    bk = k
                    br = r
                    bx = x
                    by = y
                    bz = z
            if found:
                seen += 1
            else:
                stuck[k] = S.cnt[NL]
            k += 1
        if bk < 0 or place(P, S, q[bk], br, bx, by, bz) != 0:
            break
        nq -= 1
        for k in range(bk, nq):
            q[k] = q[k + 1]
            stuck[k] = stuck[k + 1]
    return nq


@_jit
def decode(P, S, order, rots, g, buf, limit):
    """Dựng tiếp từ trạng thái đang có, theo thứ tự kiện `order` (kiện cùng điểm giao nằm liền nhau, điểm giao sau trước).

    Điểm giao chỉ được xếp khi chưa có kiện nào giao sớm hơn nằm trong thùng: kiện giao sau không bao giờ vào sau.
    Trả chi phí; dừng sớm khi chắc chắn chi phí lớn hơn `limit`.
    """
    n = P.n
    i = 0
    lost = 0.0
    while i < n:
        st = P.stop[order[i]]
        nq = 0
        j = i
        while j < n and P.stop[order[j]] == st:
            if S.placed[order[j]] == 0:
                S.queue[nq] = order[j]
                nq += 1
            j += 1
        if nq and st <= S.cnt[LOW]:
            nq = fill_group(P, S, g, rots, buf, nq)
        if nq:
            for k in range(nq):
                lost += P.vol[S.queue[k]] * 10.0 / P.vol_all + 0.15
            if lost > limit:
                return INF
        i = j
    return cost(P, S)


@_jit
def cost(P, S):
    """Điều phải giảm: thể tích hàng bị bỏ lại trước, rồi số kiện bị bỏ lại, rồi chiều dài thùng đã dùng.

    Còn kiện bị bỏ lại thì cộng thêm 0,3, bằng mức cao nhất của phần chiều dài: cách đủ kiện luôn hơn cách thiếu kiện, dù kiện
    thiếu nhỏ tới đâu."""
    left = P.n - S.cnt[NPK]
    return ((P.vol_all - S.tot[VOL]) * 10.0 / P.vol_all + left * 0.15 + (0.3 if left > 0 else 0.0)
            + 0.3 * S.cnt[MAXX] / P.L)


# ------------------------------------------------------------------ số ngẫu nhiên: xorshift64*, trạng thái nằm trong mảng một ô
_S12, _S25, _S27, _S11, _MULT = (np.uint64(v) for v in (12, 25, 27, 11, 0x2545F4914F6CDD1D))
_S32 = np.uint64(32)


@_jit
def rnd(rng):
    """Số thực đều trong [0, 1)."""
    x = rng[0]
    x ^= x >> _S12
    x ^= x << _S25
    x ^= x >> _S27
    rng[0] = x
    return float((x * _MULT) >> _S11) * (1.0 / 9007199254740992.0)


@_jit
def below(rng, n):
    """Số nguyên đều trong 0..n-1. `rnd` nhỏ hơn 1 ít nhất 2^-53 nên tích không bao giờ tròn lên thành n."""
    return int(rnd(rng) * n)


@_jit
def gauss(rng):
    """Số chuẩn N(0, 1)."""
    u = rnd(rng)
    return math.sqrt(-2.0 * math.log(1.0 - u)) * math.cos(2.0 * math.pi * rnd(rng))


# ------------------------------------------------------------------ bộ nhớ của phần tìm kiếm
# Ngăn giữ cách xếp: chỗ SA đang đứng; chi phí thấp nhất; rồi các tiêu chí của `r3_plan`: gọn một ngăn, gom
# điểm giao và vững mỗi tiêu chí `RANKS` ngăn liền nhau (hạng nhất, nhì, ba) vì cách tốt nhất của chúng có thể trùng nhau;
# cuối cùng là các ngăn dự phòng cho cách xếp khác chỗ đặt mà hoà khoá với một hạng, để vẫn đủ ba phương án khi ít khoá
RANKS = 3
CUR, BEST, SHORT, GROUPED, LOWEST, SPARE = 0, 1, 2, 3, 3 + RANKS, 3 + 2 * RANKS
SLOTS = SPARE + RANKS - 1
# H.num: số lượt dựng; số lượt từ lần có kỷ lục gần nhất; beam rộng nhất đã dùng; số vòng beam
EVALS, SINCE, WIDE, ROUNDS = range(4)
CUR_COST, BEST_COST, TALL_STEP = range(3)      # H.val: hai chi phí; bước làm tròn của khối lượng × độ cao (theo lưới)
FAR_OUT = 1 << 30

# Một cách dựng: thứ tự kiện (điểm giao sau trước), hướng ưa thích của từng kiện (-1: tuỳ), chín trọng số, số kiện nhìn trước.
Gene = namedtuple("Gene", "order rots g buf")

Search = namedtuple("Search", (
    "rng "                     # trạng thái số ngẫu nhiên
    "base lo hi key mark "     # kiện theo điểm giao giảm dần; đầu và cuối đoạn cùng điểm giao của từng vị trí; hai mảng nháp
    "cur best new "            # ba cách dựng: SA đang đứng, chi phí thấp nhất, đang thử
    "rows count marks "        # các cách xếp được giữ: (kiện, hướng, x, y, z) theo thứ tự đặt; số kiện; dấu chỗ đặt
    "keys now near far "       # khoá so sánh của từng ngăn; nháp: khoá, mút trong, mút ngoài của từng điểm giao
    "num val"))


@_jit
def fresh(P, H, G, kind):
    """Cách dựng khởi đầu kiểu `kind`: trong từng điểm giao kiện to đi trước; ba thước đo "to", nhiễu tăng dần theo `kind`."""
    base = H.base
    lo = H.lo
    key = H.key
    order = G.order
    for p in range(P.n):
        i = base[p]
        l, w, h = float(P.dims[i, 0, 0]), float(P.dims[i, 0, 1]), float(P.dims[i, 0, 2])
        if kind % 3 == 0:
            v = P.vol[i]
        elif kind % 3 == 1:
            v = max(l * w, l * h, w * h) ** 1.5
        else:
            v = P.vol[i] * (1.0 + 0.5 * min(1.0, P.cap[i] / 500.0))
        if kind > 2:
            v *= math.exp(0.15 * gauss(H.rng))
        q = p
        while q > lo[p] and key[q - 1] < v:        # chèn vào đoạn của điểm giao; bằng nhau thì giữ thứ tự đầu vào
            key[q] = key[q - 1]
            order[q] = order[q - 1]
            q -= 1
        key[q] = v
        order[q] = i
        G.rots[p] = -1
    g = G.g
    odd = kind % 2 == 1
    g[W_XEND] = 1.2 if odd else 2.0
    g[W_Z] = 0.3
    g[W_ZTOP] = 0.0
    g[W_TOUCH] = 1.6 if odd else 1.0
    g[W_VOL] = 0.6
    g[W_X] = 0.0
    g[W_QUEUE] = 0.5
    g[W_ROT] = 0.5
    g[W_FLUSH] = 1.0
    if kind > 1:
        for j in range(KNOBS):
            g[j] *= math.exp(0.3 * gauss(H.rng))
        g[W_ZTOP] = 0.3 * gauss(H.rng)
    G.buf[0] = 6 if kind % 4 == 3 else (3 if kind % 4 == 2 else 1)


@_jit
def copy_gene(P, src, dst):
    for i in range(P.n):
        dst.order[i] = src.order[i]
        dst.rots[i] = src.rots[i]
    for j in range(KNOBS):
        dst.g[j] = src.g[j]
    dst.buf[0] = src.buf[0]


@_jit
def store(P, S, H, slot):
    """Chép cách xếp đang có vào ngăn `slot`."""
    first = P.obs.shape[0]
    m = S.cnt[NPK]
    for i in range(m):
        c = first + i
        H.rows[slot, i, 0] = S.bid[c]
        H.rows[slot, i, 1] = S.brot[c]
        H.rows[slot, i, 2] = S.B[X1, c]
        H.rows[slot, i, 3] = S.B[Y1, c]
        H.rows[slot, i, 4] = S.B[Z1, c]
    H.count[slot] = m


@_jit
def keep(P, S, H, slot, lead):
    """Giữ cách xếp vào `slot` khi khoá (`lead`, phần còn lại của `H.now`) nhỏ hơn hẳn khoá đang giữ."""
    now = H.now
    now[0] = lead
    m = now.shape[0]
    j = 0
    while j < m and now[j] == H.keys[slot, j]:
        j += 1
    if j == m or now[j] > H.keys[slot, j]:
        return
    for j in range(m):
        H.keys[slot, j] = now[j]
    store(P, S, H, slot)


@_jit
def look(P, S):
    """Dấu của chỗ đặt nhìn từ ngoài, cùng nghĩa với `r3_plan.signature`: không theo thứ tự đặt, không phân biệt hai kiện giống
    hệt nhau, toạ độ và cạnh tính tới 0,1 cm."""
    tenth = 10.0 / P.scale
    total = np.uint64(0)
    for c in range(P.obs.shape[0], S.cnt[NB]):
        pk = S.bid[c]
        x = np.uint64(P.stop[pk]) * _MULT + np.uint64(int(P.weight[pk] * 1000.0 + 0.5))
        for side in (X1, X2, Y1, Y2, Z1, Z2):
            x ^= x >> _S32
            x = x * _MULT + np.uint64(int(S.B[side, c] * tenth + 0.5))
        x ^= x >> _S32
        x *= _MULT
        total += x ^ (x >> _S32)
    return total


@_jit
def keep_spare(P, S, H, tied):
    """Cách xếp hoà khoá với hạng ở ngăn `tied`: khác chỗ đặt của hạng ấy và của các ngăn dự phòng thì vào ngăn dự phòng còn
    trống, đến trước giữ trước. Ngăn dự phòng đầy thì không tốn gì."""
    if H.count[SLOTS - 1] > 0:
        return
    mark = look(P, S)
    if mark == H.marks[tied]:
        return
    at = SPARE
    while H.count[at] > 0:
        if mark == H.marks[at]:
            return
        at += 1
    H.marks[at] = mark
    store(P, S, H, at)


@_jit
def keep_ranked(P, S, H, slot, lead):
    """Như `keep`, nhưng giữ `RANKS` hạng từ ngăn `slot`, mỗi hạng một khoá khác nhau. Khoá khác nhau thì cách xếp khác nhau.
    Trả ngăn của hạng hoà khoá với cách xếp này, -1 khi không hoà."""
    now = H.now
    now[0] = lead
    m = now.shape[0]
    at = slot
    while at < slot + RANKS:
        j = 0
        while j < m and now[j] == H.keys[at, j]:
            j += 1
        if j == m:
            return at
        if now[j] < H.keys[at, j]:
            break
        at += 1
    if at == slot + RANKS:
        return -1
    for to in range(slot + RANKS - 1, at, -1):     # đẩy các hạng sau xuống một bậc
        for j in range(m):
            H.keys[to, j] = H.keys[to - 1, j]
        H.count[to] = H.count[to - 1]
        H.marks[to] = H.marks[to - 1]
        for i in range(H.count[to]):
            for j in range(5):
                H.rows[to, i, j] = H.rows[to - 1, i, j]
    for j in range(m):
        H.keys[at, j] = now[j]
    H.marks[at] = look(P, S)
    store(P, S, H, at)
    return -1


@_jit
def note(P, S, H):
    """Đưa cách xếp vừa dựng qua ba tiêu chí của `r3_plan` (cùng khoá so sánh `compare_key`: nhiều kiện hơn, ngắn hơn, rồi điểm
    giao sớm gần cửa hơn). Gom điểm giao và vững nhất chỉ nhận cách xếp đủ kiện, như `PlanPool`."""
    first = P.obs.shape[0]
    near = H.near
    far = H.far
    ns = near.shape[0]
    for s in range(ns):
        near[s] = FAR_OUT
        far[s] = -1
    tall = 0.0
    for c in range(first, S.cnt[NB]):
        pk = S.bid[c]
        s = P.stop[pk]
        near[s] = min(near[s], S.B[X1, c])
        far[s] = max(far[s], S.B[X2, c])
        tall += P.weight[pk] * S.B[Z1, c]
    now = H.now
    now[1] = -S.cnt[NPK]
    now[2] = S.cnt[MAXX]
    j = 3
    cross = 0                                      # mọi cặp điểm giao, như `r3_plan.stop_overlap`
    for s in range(ns):
        if far[s] < 0:
            continue
        now[j] = -near[s]
        j += 1
        for t in range(s):
            if far[t] >= 0:
                cross += max(0, min(far[t], far[s]) - max(near[t], near[s]))
    while j < now.shape[0]:                        # ít điểm giao hơn: phần thiếu xếp trước mọi số, như so tuple ngắn dài
        now[j] = -INF
        j += 1
    keep(P, S, H, SHORT, 0.0)
    if S.cnt[NPK] == P.n:
        tied = keep_ranked(P, S, H, GROUPED, float(cross))
        if tied >= 0:                              # chỉ cần xét ở đây: chưa đủ hạng thì mọi cách không vào hạng đều hoà khoá
            keep_spare(P, S, H, tied)
        keep_ranked(P, S, H, LOWEST, math.floor(tall / H.val[TALL_STEP] + 0.5))


@_jit
def finish(P, S, H, G, limit):
    """Dựng tiếp từ trạng thái đang có tới hết theo `G` và ghi nhận kết quả. Trả chi phí, INF khi chắc chắn hơn `limit`."""
    c = decode(P, S, G.order, G.rots, G.g, G.buf[0], limit)
    H.num[EVALS] += 1
    if c < INF:
        note(P, S, H)
        if c < H.val[BEST_COST] - 1e-9:
            H.val[BEST_COST] = c
            copy_gene(P, G, H.best)
            store(P, S, H, BEST)
    return c


@_jit
def try_gene(P, S, H, G, limit):
    """Một lượt dựng từ thùng rỗng theo cách dựng `G`."""
    reset(P, S, G.g)
    return finish(P, S, H, G, limit)


# ------------------------------------------------------------------ beam search
# Kho trạng thái dựng dở: các mảng của `State` mô tả phần đã xếp, thêm chiều đầu là số ngăn. Vùng nháp không cất.
Store = namedtuple("Store", "B bid brot rec cap sp sj sf px py pz pa ex ey ez pf order free placed cnt tot")

Beam = namedtuple("Beam", (
    "here "                    # trạng thái đang dựng, nhìn như kho một ngăn (cùng bộ nhớ với `State`)
    "kept "                    # hai đời trạng thái, mỗi đời một nửa số ngăn
    "mark turn "               # loại kiện (`P.sig`) đã xét trong lượt đang chạy; số lượt
    "top score "               # các nước đi của một trạng thái: (kiện, hướng, x, y, z); điểm
    "kid value"))              # các con được giữ: (ngăn cha, kiện, hướng, x, y, z); chi phí khi dựng tới hết


@_jit
def clone(P, A, i, C, j):
    """Chép trạng thái ở ngăn `i` của kho `A` sang ngăn `j` của kho `C`, chỉ phần đang dùng.

    Cột sau hộp cuối của `B` ở đích trở về -1 (lượt quét đọc cả cột đó); sổ sinh điểm bắt đầu lại, vì nó chỉ có nghĩa
    trong lúc xếp một nhóm.
    """
    nb = A.cnt[i, NB]
    for a in range(8):
        for q in range(nb):
            C.B[j, a, q] = A.B[i, a, q]
        for q in range(nb, C.cnt[j, NB]):
            C.B[j, a, q] = -1
    for q in range(nb):
        C.bid[j, q] = A.bid[i, q]
        C.brot[j, q] = A.brot[i, q]
        C.rec[j, q] = A.rec[i, q]
        C.cap[j, q] = A.cap[i, q]
    for q in range(nb + 1):
        C.sp[j, q] = A.sp[i, q]
    for q in range(A.cnt[i, NS]):
        C.sj[j, q] = A.sj[i, q]
        C.sf[j, q] = A.sf[i, q]
    for q in range(A.cnt[i, NP]):
        C.px[j, q] = A.px[i, q]
        C.py[j, q] = A.py[i, q]
        C.pz[j, q] = A.pz[i, q]
        C.pa[j, q] = A.pa[i, q]
        C.ex[j, q] = A.ex[i, q]
        C.ey[j, q] = A.ey[i, q]
        C.ez[j, q] = A.ez[i, q]
        C.pf[j, q] = A.pf[i, q]
    for q in range(A.cnt[i, NO]):
        C.order[j, q] = A.order[i, q]
    for q in range(A.cnt[i, NF]):
        C.free[j, q] = A.free[i, q]
    for q in range(P.n):
        C.placed[j, q] = A.placed[i, q]
    for q in range(A.cnt.shape[1]):
        C.cnt[j, q] = A.cnt[i, q]
    for q in range(A.tot.shape[1]):
        C.tot[j, q] = A.tot[i, q]
    C.cnt[j, NL] = 0
    C.cnt[j, FULL] = 0


@_jit
def tops(P, S, H, M, G, most, buf):
    """Tối đa `most` nước đi (kiện, hướng, chỗ) điểm thấp nhất của trạng thái đang có, thấp trước, ghi vào `M.top`. Trả số nước.

    Đi theo từng điểm giao, xa cửa trước; điểm giao đầu tiên còn kiện đặt được là điểm giao duy nhất được xét. Trong đó xét
    tới khi có `buf` loại kiện đặt được, mỗi loại một đại diện. Kiện giao sau không đứng trước kiện giao trước đã xếp.
    """
    g = G.g
    zt = float(P.zt)
    m = 0
    i = 0
    while i < P.n and m == 0:
        j = H.hi[i]
        if P.stop[G.order[i]] <= S.cnt[LOW]:
            M.turn[0] += 1
            turn = M.turn[0]
            seen = 0
            for p in range(i, j):
                if seen == buf:
                    break
                pk = G.order[p]
                if S.placed[pk] != 0 or M.mark[P.sig[pk]] == turn or S.tot[KG] + P.weight[pk] > P.payload:
                    continue
                M.mark[P.sig[pk]] = turn
                fits = False
                for r in range(P.nrot[pk]):
                    pre = g[W_XEND] * P.dims[pk, r, 0] / P.L + g[W_ZTOP] * P.dims[pk, r, 2] / zt - g[W_VOL] * P.vol[pk]
                    sc, x, y, z, _ = best_spot(P, S, pk, r, pre, g, -1, INF, False)
                    if x < 0:
                        continue
                    fits = True
                    if m == most:
                        if sc >= M.score[m - 1]:
                            continue
                        m -= 1
                    q = m
                    while q > 0 and M.score[q - 1] > sc:
                        M.score[q] = M.score[q - 1]
                        for a in range(5):
                            M.top[q, a] = M.top[q - 1, a]
                        q -= 1
                    M.score[q] = sc
                    M.top[q, 0] = pk
                    M.top[q, 1] = r
                    M.top[q, 2] = x
                    M.top[q, 3] = y
                    M.top[q, 4] = z
                    m += 1
                if fits:
                    seen += 1
        i = j
    return m


@_jit
def keep_kid(M, kids, width, value, parent, q):
    """Chèn con (ngăn cha, nước đi thứ `q`) vào bảng `width` con rẻ nhất, rẻ trước. Trả số con đang giữ.

    Hai con cùng chi phí (lệch không quá 1e-9) coi như một cách xếp: giữ con tới trước.
    """
    at = 0
    while at < kids and M.value[at] < value - 1e-9:
        at += 1
    if at == width or (at < kids and M.value[at] <= value + 1e-9):
        return kids
    last = min(kids, width - 1)
    for j in range(last, at, -1):
        M.value[j] = M.value[j - 1]
        for a in range(6):
            M.kid[j, a] = M.kid[j - 1, a]
    M.value[at] = value
    M.kid[at, 0] = parent
    for a in range(5):
        M.kid[at, 1 + a] = M.top[q, a]
    return last + 1


@_jit
def full(P, H):
    """Cách tốt nhất đang có đã xếp đủ mọi kiện chưa."""
    return H.count[BEST] == P.n


@_jit
def sweep(P, S, H, M, G, width, stop_at, cut, goal):
    """Một vòng beam từ thùng rỗng, hay từ `cut` kiện đầu của cách tốt nhất đang có: mỗi trạng thái đi thử
    `width` nước tốt nhất, mỗi nước dựng tới hết để biết giá, giữ lại `width` con rẻ nhất rồi đi tiếp. Mọi cách xếp dựng ra đều
    qua `finish` nên không mất cách nào đáng giữ. `goal`: dừng ngay khi có cách đủ kiện."""
    half = M.kept.cnt.shape[0] // 2
    reset(P, S, G.g)
    replay(P, S, H, BEST, cut)
    clone(P, M.here, 0, M.kept, 0)
    now = 0
    alive = 1
    while alive > 0:
        kids = 0
        for b in range(alive):
            clone(P, M.kept, now + b, M.here, 0)
            m = tops(P, S, H, M, G, width, max(4, 2 * width))
            for q in range(m):
                if S.halt[0] != 0 or H.num[EVALS] >= stop_at:
                    return
                if q > 0:
                    clone(P, M.kept, now + b, M.here, 0)
                if place(P, S, M.top[q, 0], M.top[q, 1], M.top[q, 2], M.top[q, 3], M.top[q, 4]) != 0:
                    continue                       # hết chỗ ghi: nước đi này không dùng được
                value = finish(P, S, H, G, M.value[kids - 1] if kids == width else INF)
                if S.halt[0] != 0 or (goal and full(P, H)):
                    return                         # xong, hoặc lượt dựng bị cắt giữa chừng, giá của nó không so được
                if value < INF:
                    kids = keep_kid(M, kids, width, value, now + b, q)
        then = half - now
        alive = 0
        for k in range(kids):
            clone(P, M.kept, M.kid[k, 0], M.here, 0)
            if place(P, S, M.kid[k, 1], M.kid[k, 2], M.kid[k, 3], M.kid[k, 4], M.kid[k, 5]) == 0:
                clone(P, M.here, 0, M.kept, then + alive)
                alive += 1
        now = then


@_jit
def beam(P, S, H, M, stop_at, goal):
    """Beam search tới khi đủ `stop_at` lượt dựng, có cờ dừng, không còn nước đi nào, hoặc (`goal`) có cách đủ kiện.

    Bề rộng bắt đầu ở 3, sau mỗi bốn vòng nhân 1,6, và không bao giờ quá số ngăn đã cấp. Cứ bốn vòng: hai vòng giữ lại một
    phần đầu (chọn ngẫu nhiên, tới 70 %) của cách tốt nhất và chỉ dựng lại phần sau, rẻ hơn nên đi được nhiều vòng hơn; một
    vòng theo cách dựng mới; một vòng theo cách tốt nhất (có nhiễu) từ thùng rỗng.
    """
    most = min(M.kept.cnt.shape[0] // 2, M.score.shape[0], M.top.shape[0], M.kid.shape[0], M.value.shape[0])
    G = H.new
    wide = 3.0
    turn = 0
    while most > 0 and S.halt[0] == 0 and H.num[EVALS] < stop_at and not (goal and full(P, H)):
        cut = 0
        if turn % 4 == 1:
            fresh(P, H, G, 3 + below(H.rng, 6))
        else:
            copy_gene(P, H.best, G)
            if turn > 0:
                for i in range(KNOBS):
                    if i != W_ZTOP:
                        G.g[i] *= math.exp(0.25 * gauss(H.rng))
            for q in range(P.n):
                G.rots[q] = -1
            if turn > 2 and turn % 2 == 0:
                cut = int(H.count[BEST] * 0.7 * rnd(H.rng))
        G.buf[0] = 1
        width = min(int(wide), most)
        H.num[WIDE] = max(H.num[WIDE], width)
        before = H.num[EVALS]
        sweep(P, S, H, M, G, width, stop_at, cut, goal)
        H.num[ROUNDS] += 1
        if H.num[EVALS] == before and cut == 0:    # không kiện nào đặt được: quay thêm vòng cũng vậy
            break
        turn += 1
        if turn % 4 == 0 and wide < most:
            wide *= 1.6


# ------------------------------------------------------------------ SA: đổi dần cách dựng, giữ phần đầu của cách xếp
HOT, COLD = 0.1, 0.02      # nhiệt độ lúc đầu và lúc hết ngân sách, cùng đơn vị với `cost`
PATIENCE = 1500            # bấy nhiêu lượt không có kỷ lục mới thì quay về cách tốt nhất
HEAVIEST = 50.0            # trần của mỗi trọng số: trọng số lúc này không ảnh hưởng gì vẫn không trôi tới vô cực


@_jit
def back_to_best(P, H):
    """Đưa chỗ đứng của SA về cách xếp rẻ nhất."""
    copy_gene(P, H.best, H.cur)
    m = H.count[BEST]
    for i in range(m):
        for a in range(5):
            H.rows[CUR, i, a] = H.rows[BEST, i, a]
    H.count[CUR] = m
    H.val[CUR_COST] = H.val[BEST_COST]
    H.num[SINCE] = 0


@_jit
def replay(P, S, H, slot, cut):
    """Đặt lại `cut` kiện đầu của ngăn `slot` vào thùng rỗng, đúng thứ tự và chỗ cũ. Trả số kiện đã đặt (ít hơn khi hết chỗ ghi)."""
    m = 0
    while m < cut and place(P, S, H.rows[slot, m, 0], H.rows[slot, m, 1], H.rows[slot, m, 2], H.rows[slot, m, 3], H.rows[slot, m, 4]) == 0:
        m += 1
    return m


@_jit
def reopen(P, S, H, G):
    """Mở một hành lang thông ra cửa quanh một kiện chọn ngẫu nhiên của chỗ SA đang đứng: đặt lại mọi kiện nằm ngoài hành lang mà
    vẫn đúng luật (`spot_ok`), các kiện tháo ra để `decode` xếp lại cùng kiện còn thiếu. Kiện giao sớm hơn kiện được chọn cũng
    tháo hết, vì kiện giao sau không được vào sau chúng. `replay` chỉ bỏ được phần đuôi; hàm này bỏ được một góc."""
    rng = H.rng
    rows = H.rows
    m = H.count[CUR]
    c = below(rng, m)
    pk = rows[CUR, c, 0]
    r = rows[CUR, c, 1]
    stop = P.stop[pk]
    x0 = np.int64(rows[CUR, c, 2])
    y0 = np.int64(rows[CUR, c, 3])
    y1 = np.int64(y0 + P.dims[pk, r, 1])
    z0 = np.int64(0)
    u = rnd(rng)
    if u >= 0.35:                                  # chỉ tháo từ độ cao của kiện đó trở lên
        z0 = np.int64(rows[CUR, c, 4])
    if 0.35 <= u < 0.7:
        y0 = np.int64(0)
        y1 = np.int64(P.W)
    else:
        y0 = np.int64(y0 - int(rnd(rng) * 0.5 * P.W))
        y1 = np.int64(y1 + int(rnd(rng) * 0.5 * P.W))
    for i in range(m):
        q = rows[CUR, i, 0]
        t = rows[CUR, i, 1]
        x = rows[CUR, i, 2]
        y = rows[CUR, i, 3]
        z = rows[CUR, i, 4]
        if P.stop[q] < stop:
            break
        if (P.stop[q] == stop and x + P.dims[q, t, 0] > x0 and y < y1 and y + P.dims[q, t, 1] > y0
                and z + P.dims[q, t, 2] > z0):
            continue
        if spot_ok(P, S, q, t, x, y, z) == 0:
            place(P, S, q, t, x, y, z)


@_jit
def shift(order, a, b):
    """Rút kiện ở vị trí `a`, chèn vào vị trí `b`; các kiện ở giữa giữ nguyên thứ tự."""
    pk = order[a]
    step = 1 if b > a else -1
    while a != b:
        order[a] = order[a + step]
        a += step
    order[b] = pk


@_jit
def left_out(P, H, order):
    """Vị trí trong `order` của một kiện chưa có trong cách xếp SA đang đứng, chọn đều; -1 khi không còn kiện nào."""
    mark = H.mark
    for i in range(P.n):
        mark[i] = 0
    for i in range(H.count[CUR]):
        mark[H.rows[CUR, i, 0]] = 1
    pick = -1
    out = 0
    for p in range(P.n):
        if mark[order[p]] == 0 and P.nrot[order[p]] > 0:
            out += 1
            if below(H.rng, out) == 0:
                pick = p
    return pick


@_jit
def mutate(P, H, G):
    """Một thay đổi nhỏ trên cách dựng `G`: chỗ của một kiện trong thứ tự của điểm giao mình, hướng ưa thích của nó, một trọng số,
    hoặc số kiện nhìn trước. Thứ tự giữa các điểm giao không bao giờ đổi."""
    rng = H.rng
    order = G.order
    u = rnd(rng)
    a = below(rng, P.n)
    if u >= 0.88:                                  # đẩy một kiện đang bị bỏ lại lên sớm hơn trong điểm giao của nó
        p = left_out(P, H, order)
        if p >= 0:
            if p > H.lo[p]:
                shift(order, p, H.lo[p] + below(rng, p - H.lo[p]))
            return
    elif u >= 0.80:
        G.buf[0] = (1, 1, 2, 3, 5, 8)[below(rng, 6)]
        return
    elif u >= 0.55:
        i = below(rng, KNOBS)
        if i == W_ZTOP:
            G.g[i] = min(max(G.g[i] + 0.2 * gauss(rng), -HEAVIEST), HEAVIEST)
        else:
            G.g[i] = min(G.g[i] * math.exp(0.35 * gauss(rng)), HEAVIEST)
        return
    elif u >= 0.35:
        pk = order[a]
        G.rots[pk] = below(rng, P.nrot[pk]) if P.nrot[pk] > 1 and rnd(rng) < 0.75 else -1
        return
    b = H.lo[a] + below(rng, H.hi[a] - H.lo[a])
    if rnd(rng) < 0.5:
        order[a], order[b] = order[b], order[a]
    else:
        shift(order, a, b)


@_jit
def anneal(P, S, H, base, slope, stop_at, goal):
    """SA từ chỗ đang đứng (lần đầu: từ cách tốt nhất) tới khi đủ `stop_at` lượt dựng, có cờ dừng, hoặc
    (`goal`) có cách đủ kiện.

    Phần ngân sách đã tiêu là `base + slope × số lượt dựng`; nhiệt độ giảm theo nó từ HOT xuống COLD. Ở đây không đọc giờ, nên chạy
    liền một mạch hay chia nhiều lần gọi với cùng `base`, `slope` ra đúng một kết quả.
    """
    rng = H.rng
    G = H.new
    if P.n == 0:
        return
    if H.val[CUR_COST] >= INF:
        back_to_best(P, H)
    while S.halt[0] == 0 and H.num[EVALS] < stop_at and not (goal and full(P, H)):
        heat = HOT * (COLD / HOT) ** min(base + slope * H.num[EVALS], 1.0)
        copy_gene(P, H.cur, G)
        mutate(P, H, G)
        if rnd(rng) < 0.4:
            mutate(P, H, G)
        if rnd(rng) < 0.2:
            mutate(P, H, G)
        reset(P, S, G.g)
        m = H.count[CUR]
        if m > 4 and rnd(rng) < 0.6:
            reopen(P, S, H, G)
        elif m > 4 and rnd(rng) < 0.6:
            replay(P, S, H, CUR, int(m * rnd(rng) * 0.95))
        limit = H.val[CUR_COST] - heat * math.log(1.0 - rnd(rng))
        record = H.val[BEST_COST]
        c = finish(P, S, H, G, limit)
        if S.halt[0] != 0:
            return
        H.num[SINCE] += 1
        if c <= limit:
            copy_gene(P, G, H.cur)
            store(P, S, H, CUR)
            H.val[CUR_COST] = c
        if H.val[BEST_COST] < record:
            H.num[SINCE] = 0
        elif H.num[SINCE] > PATIENCE:
            back_to_best(P, H)
