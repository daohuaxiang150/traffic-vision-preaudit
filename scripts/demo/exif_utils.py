from __future__ import annotations


def decimal_to_dms_rational(deg: float) -> tuple[tuple[int, int], tuple[int, int], tuple[int, int]]:
    abs_deg = abs(deg)
    total_ten_thousandths = round(abs_deg * 3600.0 * 10000.0)
    d, rem = divmod(total_ten_thousandths, 3600 * 10000)
    m, s_num = divmod(rem, 60 * 10000)
    return ((d, 1), (m, 1), (s_num, 10000))
