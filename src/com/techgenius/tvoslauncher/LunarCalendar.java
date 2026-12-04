package com.techgenius.tvoslauncher;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Pure-Java Vietnamese Lunar Calendar converter (UTC+7 astronomical algorithm by Ho Ngoc Duc).
 */
final class LunarCalendar {

    private static final double TIME_ZONE = 7.0;

    private static final int[] LUNAR_HOLIDAY_KEYS = {
        101, 102, 103, 115,
        303, 310, 415, 505,
        707, 715, 815, 909,
        1010, 1015, 1223
    };

    private static final String[] LUNAR_HOLIDAY_NAMES = {
        "T\u1ebft Nguy\u00ean \u0110\u00e1n (1/1 \u00c2L)",
        "M\u00f9ng 2 T\u1ebft (2/1 \u00c2L)",
        "M\u00f9ng 3 T\u1ebft (3/1 \u00c2L)",
        "R\u1eb1m th\u00e1ng Gi\u00eang (15/1 \u00c2L)",
        "T\u1ebft H\u00e0n Th\u1ef1c (3/3 \u00c2L)",
        "Gi\u1ed7 T\u1ed5 H\u00f9ng V\u01b0\u01a1ng (10/3 \u00c2L)",
        "L\u1ec5 Ph\u1eadt \u0110\u1ea3n (15/4 \u00c2L)",
        "T\u1ebft \u0110oan Ng\u1ecd (5/5 \u00c2L)",
        "L\u1ec5 Th\u1ea5t T\u1ecbch (7/7 \u00c2L)",
        "R\u1eb1m th\u00e1ng B\u1ea3y \u00b7 Vu Lan (15/7 \u00c2L)",
        "T\u1ebft Trung thu (15/8 \u00c2L)",
        "T\u1ebft Tr\u00f9ng C\u1eedu (9/9 \u00c2L)",
        "T\u1ebft C\u01a1m m\u1edbi (10/10 \u00c2L)",
        "R\u1eb1m th\u00e1ng M\u01b0\u1eddi \u00b7 H\u1ea1 Nguy\u00ean (15/10 \u00c2L)",
        "\u00d4ng C\u00f4ng \u00d4ng T\u00e1o (23/12 \u00c2L)"
    };

    private static final int[] SOLAR_HOLIDAY_KEYS = {
        101, 203, 214, 227,
        308, 326, 430, 501,
        507, 519, 601, 628,
        727, 819, 902, 1010,
        1013, 1020, 1120, 1222,
        1224, 1225
    };

    private static final String[] SOLAR_HOLIDAY_NAMES = {
        "T\u1ebft D\u01b0\u01a1ng l\u1ecbch (1/1)",
        "Th\u00e0nh l\u1eadp \u0110\u1ea3ng CSVN (3/2)",
        "L\u1ec5 T\u00ecnh nh\u00e2n (14/2)",
        "Ng\u00e0y Th\u1ea7y thu\u1ed1c VN (27/2)",
        "Qu\u1ed1c t\u1ebf Ph\u1ee5 n\u1eef (8/3)",
        "Th\u00e0nh l\u1eadp \u0110o\u00e0n TNCS (26/3)",
        "Gi\u1ea3i ph\u00f3ng mi\u1ec1n Nam (30/4)",
        "Qu\u1ed1c t\u1ebf Lao \u0111\u1ed9ng (1/5)",
        "Chi\u1ebfn th\u1eafng \u0110i\u1ec7n Bi\u00ean Ph\u1ee7 (7/5)",
        "Ng\u00e0y sinh Ch\u1ee7 t\u1ecbch H\u1ed3 Ch\u00ed Minh (19/5)",
        "Qu\u1ed1c t\u1ebf Thi\u1ebfu nhi (1/6)",
        "Ng\u00e0y Gia \u0111\u00ecnh Vi\u1ec7t Nam (28/6)",
        "Ng\u00e0y Th\u01b0\u01a1ng binh Li\u1ec7t s\u0129 (27/7)",
        "C\u00e1ch m\u1ea1ng Th\u00e1ng T\u00e1m (19/8)",
        "Qu\u1ed1c kh\u00e1nh Vi\u1ec7t Nam (2/9)",
        "Gi\u1ea3i ph\u00f3ng Th\u1ee7 \u0111\u00f4 (10/10)",
        "Ng\u00e0y Doanh nh\u00e2n VN (13/10)",
        "Ng\u00e0y Ph\u1ee5 n\u1eef Vi\u1ec7t Nam (20/10)",
        "Ng\u00e0y Nh\u00e0 gi\u00e1o Vi\u1ec7t Nam (20/11)",
        "Ng\u00e0y Q\u0110ND Vi\u1ec7t Nam (22/12)",
        "\u0110\u00eam Gi\u00e1ng sinh (24/12)",
        "L\u1ec5 Gi\u00e1ng sinh (25/12)"
    };

    static final class LunarDate {
        final int day;
        final int month;
        final int year;
        final boolean leap;

        LunarDate(int day, int month, int year, boolean leap) {
            this.day = day;
            this.month = month;
            this.year = year;
            this.leap = leap;
        }

        String shortDayMonth() {
            return day + "/" + month + (leap ? "*" : "");
        }

        String formatLong() {
            // "<d>/<m>[ nhuan] AL"
            return day + "/" + month + (leap ? " nhu\u1eadn" : "") + " \u00c2L";
        }
    }

    static final class Milestone {
        final long dayStartMs;
        final String id;
        final String title;

        Milestone(long dayStartMs, String id, String title) {
            this.dayStartMs = dayStartMs;
            this.id = id;
            this.title = title;
        }
    }

    private LunarCalendar() {}

    static LunarDate today() {
        Calendar cal = Calendar.getInstance();
        return solarToLunar(
                cal.get(Calendar.DAY_OF_MONTH),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.YEAR));
    }

    static LunarDate solarToLunar(int dd, int mm, int yy) {
        int dayNumber = jdFromDate(dd, mm, yy);
        int k = (int) Math.floor((dayNumber - 2415021.076998695) / 29.530588853);
        int monthStart = getNewMoonDay(k + 1, TIME_ZONE);
        if (monthStart > dayNumber) {
            monthStart = getNewMoonDay(k, TIME_ZONE);
        }
        int a11 = getLunarMonth11(yy, TIME_ZONE);
        int b11 = a11;
        int lunarYear;
        if (a11 >= monthStart) {
            lunarYear = yy;
            a11 = getLunarMonth11(yy - 1, TIME_ZONE);
        } else {
            lunarYear = yy + 1;
            b11 = getLunarMonth11(yy + 1, TIME_ZONE);
        }
        int lunarDay = dayNumber - monthStart + 1;
        int diff = (int) Math.floor((monthStart - a11) / 29.0);
        boolean lunarLeap = false;
        int lunarMonth = diff + 11;
        if (b11 - a11 > 365) {
            int leapMonthDiff = getLeapMonthOffset(a11, TIME_ZONE);
            if (diff >= leapMonthDiff) {
                lunarMonth = diff + 10;
                if (diff == leapMonthDiff) {
                    lunarLeap = true;
                }
            }
        }
        if (lunarMonth > 12) {
            lunarMonth -= 12;
        }
        if (lunarMonth >= 11 && diff < 4) {
            lunarYear -= 1;
        }
        return new LunarDate(lunarDay, lunarMonth, lunarYear, lunarLeap);
    }

    /** Generates Vietnamese lunar & national holiday milestones in [startDayMs, startDayMs + days]. */
    static List<Milestone> upcomingMilestones(long startDayMs, int days) {
        List<Milestone> out = new ArrayList<>();
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(startDayMs);
        LunarDate ld = solarToLunar(
                cal.get(Calendar.DAY_OF_MONTH),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.YEAR));
        for (int i = 0; i <= days; i++) {
            int dd = cal.get(Calendar.DAY_OF_MONTH);
            int mm = cal.get(Calendar.MONTH) + 1;
            int yy = cal.get(Calendar.YEAR);
            long dayMs = cal.getTimeInMillis();

            cal.add(Calendar.DAY_OF_MONTH, 1);
            LunarDate nextLd = solarToLunar(
                    cal.get(Calendar.DAY_OF_MONTH),
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.YEAR));

            String lunarTitle = lunarMilestoneTitle(ld, nextLd);
            if (lunarTitle != null) {
                out.add(new Milestone(dayMs, "lunar_" + yy + "_" + mm + "_" + dd, lunarTitle));
            }
            String solarTitle = lookupByKey(mm * 100 + dd, SOLAR_HOLIDAY_KEYS, SOLAR_HOLIDAY_NAMES);
            if (solarTitle != null) {
                out.add(new Milestone(dayMs, "solar_vn_" + yy + "_" + mm + "_" + dd, solarTitle));
            }
            ld = nextLd;
        }
        return out;
    }

    private static String lunarMilestoneTitle(LunarDate ld, LunarDate nextLd) {
        if (!ld.leap) {
            if (ld.month == 12 && ld.day >= 29
                    && nextLd != null && !nextLd.leap && nextLd.month == 1 && nextLd.day == 1) {
                return "T\u1ea5t ni\u00ean \u00b7 Giao th\u1eeba (" + ld.day + "/12 \u00c2L)";
            }
            String match = lookupByKey(ld.month * 100 + ld.day, LUNAR_HOLIDAY_KEYS, LUNAR_HOLIDAY_NAMES);
            if (match != null) {
                return match;
            }
        }
        if (ld.day == 1) {
            return "M\u00f9ng 1 th\u00e1ng " + ld.month + (ld.leap ? " nhu\u1eadn" : "") + " \u00c2L";
        }
        if (ld.day == 15) {
            return "R\u1eb1m th\u00e1ng " + ld.month + (ld.leap ? " nhu\u1eadn" : "") + " \u00c2L";
        }
        return null;
    }

    private static String lookupByKey(int key, int[] keys, String[] names) {
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] == key) {
                return names[i];
            }
        }
        return null;
    }

    private static int jdFromDate(int dd, int mm, int yy) {
        int a = (14 - mm) / 12;
        int y = yy + 4800 - a;
        int m = mm + 12 * a - 3;
        int jd = dd + (153 * m + 2) / 5 + 365 * y + y / 4 - y / 100 + y / 400 - 32045;
        if (jd < 2299161) {
            jd = dd + (153 * m + 2) / 5 + 365 * y + y / 4 - 32083;
        }
        return jd;
    }

    private static double newMoon(int k) {
        double T = k / 1236.85;
        double T2 = T * T;
        double T3 = T2 * T;
        double dr = Math.PI / 180.0;
        double jd1 = 2415020.75933 + 29.53058868 * k + 0.0001178 * T2 - 0.000000155 * T3;
        jd1 += 0.00033 * Math.sin((166.56 + 132.87 * T - 0.009173 * T2) * dr);
        double M = 359.2242 + 29.10535608 * k - 0.0000333 * T2 - 0.00000347 * T3;
        double Mpr = 306.0253 + 385.81691806 * k + 0.0107306 * T2 + 0.00001236 * T3;
        double F = 21.2964 + 390.67050646 * k - 0.0016528 * T2 - 0.00000239 * T3;
        double C1 = (0.1734 - 0.000393 * T) * Math.sin(M * dr) + 0.0021 * Math.sin(2 * dr * M);
        C1 -= 0.4068 * Math.sin(Mpr * dr) + 0.0161 * Math.sin(dr * 2 * Mpr);
        C1 -= 0.0004 * Math.sin(dr * 3 * Mpr);
        C1 += 0.0104 * Math.sin(dr * 2 * F) - 0.0051 * Math.sin(dr * (M + Mpr));
        C1 -= 0.0074 * Math.sin(dr * (M - Mpr)) + 0.0004 * Math.sin(dr * (2 * F + M));
        C1 -= 0.0004 * Math.sin(dr * (2 * F - M)) - 0.0006 * Math.sin(dr * (2 * F + Mpr));
        C1 += 0.0010 * Math.sin(dr * (2 * F - Mpr)) + 0.0005 * Math.sin(dr * (2 * Mpr + M));
        double deltat;
        if (T < -11) {
            deltat = 0.001 + 0.000839 * T + 0.0002261 * T2 - 0.00000845 * T3 - 0.000000081 * T * T3;
        } else {
            deltat = -0.000278 + 0.000265 * T + 0.000262 * T2;
        }
        return jd1 + C1 - deltat;
    }

    private static int getNewMoonDay(int k, double timeZone) {
        return (int) Math.floor(newMoon(k) + 0.5 + timeZone / 24.0);
    }

    private static double sunLongitude(double jdn) {
        double T = (jdn - 2451545.0) / 36525.0;
        double T2 = T * T;
        double dr = Math.PI / 180.0;
        double M = 357.52910 + 35999.05030 * T - 0.0001559 * T2 - 0.00000048 * T * T2;
        double L0 = 280.46645 + 36000.76983 * T + 0.0003032 * T2;
        double DL = (1.914600 - 0.004817 * T - 0.000014 * T2) * Math.sin(dr * M);
        DL += (0.019993 - 0.000101 * T) * Math.sin(dr * 2 * M) + 0.000290 * Math.sin(dr * 3 * M);
        double L = (L0 + DL) * dr;
        L = L - Math.PI * 2.0 * Math.floor(L / (Math.PI * 2.0));
        return L;
    }

    private static int getSunLongitude(int dayNumber, double timeZone) {
        return (int) Math.floor(sunLongitude(dayNumber - 0.5 - timeZone / 24.0) / Math.PI * 6.0);
    }

    private static int getLunarMonth11(int yy, double timeZone) {
        int off = jdFromDate(31, 12, yy) - 2415021;
        int k = (int) Math.floor(off / 29.530588853);
        int nm = getNewMoonDay(k, timeZone);
        int sunLong = getSunLongitude(nm, timeZone);
        if (sunLong >= 9) {
            nm = getNewMoonDay(k - 1, timeZone);
        }
        return nm;
    }

    private static int getLeapMonthOffset(int a11, double timeZone) {
        int k = (int) Math.floor((a11 - 2415021.076998695) / 29.530588853 + 0.5);
        int last = 0;
        int i = 1;
        int arc = getSunLongitude(getNewMoonDay(k + i, timeZone), timeZone);
        do {
            last = arc;
            i++;
            arc = getSunLongitude(getNewMoonDay(k + i, timeZone), timeZone);
        } while (arc != last && i < 14);
        return i - 1;
    }
}
