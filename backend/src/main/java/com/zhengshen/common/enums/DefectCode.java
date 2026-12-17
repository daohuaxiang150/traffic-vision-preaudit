package com.zhengshen.common.enums;

public enum DefectCode {
    R01_PHOTO_MIN_COUNT(DefectSeverity.HARD, DefectSource.RULE_ENGINE, "照片张数不足"),
    R02_PHOTO_MIN_INTERVAL_SEC(DefectSeverity.HARD, DefectSource.RULE_ENGINE, "照片拍摄时间间隔不足"),
    R03_VIDEO_MIN_DURATION_SEC(DefectSeverity.HARD, DefectSource.RULE_ENGINE, "视频录制时长不足"),
    MEDIA_MODE_INVALID(DefectSeverity.HARD, DefectSource.RULE_ENGINE, "媒体组合模式不合规"),
    R04_REPORT_DELAY_EXCEEDED(DefectSeverity.SOFT, DefectSource.RULE_ENGINE, "举报提交延迟超限"),
    R04_FUTURE_CAPTURE_TIME(DefectSeverity.RISK, DefectSource.RULE_ENGINE, "拍摄时间晚于系统当前时间"),
    R05_EXIF_TIME_MISSING(DefectSeverity.SOFT, DefectSource.METADATA, "照片缺失原始EXIF拍摄时间"),
    R05_SOFTWARE_EDITED(DefectSeverity.RISK, DefectSource.METADATA, "检测到截屏或图像编辑软件痕迹"),
    R06_GPS_MISSING(DefectSeverity.SOFT, DefectSource.METADATA, "地理坐标信息缺失"),
    R06_GPS_DRIFT_EXCEEDED(DefectSeverity.HARD, DefectSource.RULE_ENGINE, "多图GPS坐标空间偏移超限"),
    VISION_IMAGE_BLUR(DefectSeverity.SOFT, DefectSource.VISION_AI, "图像清晰度不足"),
    VISION_OVEREXPOSED(DefectSeverity.SOFT, DefectSource.VISION_AI, "图像高光过曝"),
    VISION_UNDEREXPOSED(DefectSeverity.SOFT, DefectSource.VISION_AI, "图像暗光欠曝"),
    VISION_BACKLIGHT(DefectSeverity.SOFT, DefectSource.VISION_AI, "图像逆光特征明显"),
    VISION_OCCLUSION_RISK(DefectSeverity.SOFT, DefectSource.VISION_AI, "画面边缘存在遮挡风险"),
    VISION_SUSPECTED_RESHOOT(DefectSeverity.RISK, DefectSource.VISION_AI, "疑似屏幕翻拍或截屏"),
    VISION_PLATE_MISMATCH(DefectSeverity.SOFT, DefectSource.VISION_AI, "识别车牌与申报车牌不一致"),
    VISION_PLATE_UNCLEAR(DefectSeverity.SOFT, DefectSource.VISION_AI, "车牌模糊或无法有效识别"),
    VISION_VEHICLE_NOT_DETECTED(DefectSeverity.SOFT, DefectSource.VISION_AI, "画面未检出目标车辆"),
    VISION_VEHICLE_INCONSISTENT(DefectSeverity.RISK, DefectSource.VISION_AI, "多图目标车辆外观不一致"),
    VISION_REFERENCE_MISSING(DefectSeverity.SOFT, DefectSource.VISION_AI, "画面缺乏周边参照物或标识线索"),
    AI_SERVICE_DEGRADED(DefectSeverity.RISK, DefectSource.VISION_AI, "AI视觉预审服务降级");

    private final DefectSeverity defaultSeverity;
    private final DefectSource source;
    private final String defaultName;

    DefectCode(DefectSeverity defaultSeverity, DefectSource source, String defaultName) {
        this.defaultSeverity = defaultSeverity;
        this.source = source;
        this.defaultName = defaultName;
    }

    public DefectSeverity getDefaultSeverity() {
        return defaultSeverity;
    }

    public DefectSource getSource() {
        return source;
    }

    public String getDefaultName() {
        return defaultName;
    }
}
