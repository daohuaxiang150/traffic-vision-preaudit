package com.zhengshen.citizen.core.plate

object PlateNormalizer {
    private val CLEAN_REGEX = Regex("[\\s·.\\-]")
    private val CN_PLATE_REGEX = Regex("^[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领][A-Z][A-HJ-NP-Z0-9]{5,6}[挂学警港澳]?$")

    val PROVINCE_PREFIXES = listOf(
        "京", "津", "沪", "渝", "冀", "豫", "云", "辽", "黑", "湘",
        "皖", "鲁", "新", "苏", "浙", "赣", "鄂", "桂", "甘", "晋",
        "蒙", "陕", "吉", "闽", "贵", "粤", "青", "藏", "川", "宁", "琼",
    )

    fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().replace(CLEAN_REGEX, "").uppercase()
    }

    fun formatDisplay(raw: String?): String {
        val norm = normalize(raw)
        if (norm.length < 3) return norm
        return "${norm.take(2)}·${norm.drop(2)}"
    }

    fun isValidChinesePlate(raw: String?): Boolean {
        val norm = normalize(raw)
        return norm.isNotEmpty() && CN_PLATE_REGEX.matches(norm)
    }

    fun isNewEnergyPlate(raw: String?): Boolean {
        return normalize(raw).length >= 8
    }
}
