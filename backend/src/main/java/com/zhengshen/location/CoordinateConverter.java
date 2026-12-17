package com.zhengshen.location;

public final class CoordinateConverter {

    private static final double PI = Math.PI;
    private static final double AXIS = 6378245.0;
    private static final double EE = 0.00669342162296594323;

    private CoordinateConverter() {
    }

    public record Gcj02Point(double lng, double lat) {
    }

    public record Wgs84Point(double lng, double lat) {
    }

    public static Gcj02Point wgs84ToGcj02(double wgsLng, double wgsLat) {
        if (isOutOfChina(wgsLng, wgsLat)) {
            return new Gcj02Point(wgsLng, wgsLat);
        }
        double dLat = transformLat(wgsLng - 105.0, wgsLat - 35.0);
        double dLng = transformLng(wgsLng - 105.0, wgsLat - 35.0);
        double radLat = wgsLat / 180.0 * PI;
        double magic = Math.sin(radLat);
        magic = 1.0 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((AXIS * (1.0 - EE)) / (magic * sqrtMagic) * PI);
        dLng = (dLng * 180.0) / (AXIS / sqrtMagic * Math.cos(radLat) * PI);
        return new Gcj02Point(wgsLng + dLng, wgsLat + dLat);
    }

    public static Wgs84Point gcj02ToWgs84(double gcjLng, double gcjLat) {
        if (isOutOfChina(gcjLng, gcjLat)) {
            return new Wgs84Point(gcjLng, gcjLat);
        }
        double wgsLng = gcjLng;
        double wgsLat = gcjLat;
        for (int i = 0; i < 10; i++) {
            Gcj02Point estimated = wgs84ToGcj02(wgsLng, wgsLat);
            double dLng = estimated.lng() - gcjLng;
            double dLat = estimated.lat() - gcjLat;
            wgsLng -= dLng;
            wgsLat -= dLat;
            if (Math.max(Math.abs(dLng), Math.abs(dLat)) < 1e-9) {
                break;
            }
        }
        return new Wgs84Point(wgsLng, wgsLat);
    }

    public static boolean isOutOfChina(double lng, double lat) {
        return lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * PI) + 40.0 * Math.sin(y / 3.0 * PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * PI) + 320.0 * Math.sin(y * PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLng(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * PI) + 40.0 * Math.sin(x / 3.0 * PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * PI) + 300.0 * Math.sin(x / 30.0 * PI)) * 2.0 / 3.0;
        return ret;
    }
}
