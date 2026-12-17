package com.zhengshen.citizen

import com.zhengshen.citizen.core.compliance.ComplianceConstants
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ComplianceRedlineTest {
    private val redlineRegex = Regex(
        "违法成立|构成违法|确认违法|确认违章|确认为?违停|违章成立|存在违法事实|" +
            "行政处罚决定|处罚决定书|依法予以处罚|处以?罚款|拟罚款|罚款金额|罚款\\d+|" +
            "生成罚单|驾驶证记\\d+分|驾驶证扣分|驾照扣分|扣\\d+分|记\\d+分|记分建议|扣分处罚|予以扣分",
    )
    private val negationPhrase = "不构成违法行为认定或行政处罚决定" // compliance-disclaimer

    @Test
    fun disclaimerConstantsContainStandardNegation() {
        assertTrue(ComplianceConstants.STANDARD_DISCLAIMER.contains(negationPhrase))
        assertTrue(ComplianceConstants.CAPTURE_DISCLAIMER.contains(negationPhrase))
    }

    @Test
    fun mainSourcesHaveZeroComplianceRedlineViolations() {
        val candidateDirs = listOf(
            File("src/main"),
            File("app/src/main"),
        )
        val mainDir = candidateDirs.firstOrNull { it.isDirectory }
            ?: error("Unable to locate Android src/main directory")

        val violations = mutableListOf<String>()
        val scanned = mainDir.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .toList()
        assertTrue("Expected non-empty Android source tree", scanned.isNotEmpty())

        for (file in scanned) {
            file.readLines(Charsets.UTF_8).forEachIndexed { idx, line ->
                val effective = if (line.contains("compliance-disclaimer", ignoreCase = true)) {
                    line.replace(negationPhrase, "")
                } else {
                    line
                }
                if (redlineRegex.containsMatchIn(effective)) {
                    violations.add("${file.path}:${idx + 1}: $effective")
                }
            }
        }
        assertTrue("Found redline violations:\n${violations.joinToString("\n")}", violations.isEmpty())
    }
}
