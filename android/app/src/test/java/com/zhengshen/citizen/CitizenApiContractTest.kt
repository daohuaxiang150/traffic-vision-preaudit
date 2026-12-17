package com.zhengshen.citizen

import com.zhengshen.citizen.data.remote.NetworkFactory
import com.zhengshen.citizen.data.remote.dto.LoginRequestDto
import com.zhengshen.citizen.data.remote.dto.PrecheckMediaItemDto
import com.zhengshen.citizen.data.remote.dto.PrecheckRequestDto
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CitizenApiContractTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loginAndPrecheckFollowOpenApiContract() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": "OK",
                  "message": "success",
                  "data": {
                    "accessToken": "acc-1",
                    "refreshToken": "ref-1",
                    "expiresIn": 3600,
                    "user": {
                      "id": "1001",
                      "username": "citizen01",
                      "realName": "王市民",
                      "badgeNo": null,
                      "role": "ROLE_CITIZEN"
                    }
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": "OK",
                  "message": "success",
                  "data": {
                    "passed": false,
                    "warnings": [
                      {"code": "R02_PHOTO_MIN_INTERVAL_SEC", "severity": "HARD", "message": "首尾照片拍摄间隔不足 10 秒"}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val api = NetworkFactory.createApiService(NetworkFactory.createBareClient(), server.url("/").toString())
        val loginResp = api.login(LoginRequestDto("citizen01", "Citizen@2026"))
        assertEquals("OK", loginResp.code)
        assertEquals("ROLE_CITIZEN", loginResp.data?.user?.role)

        val precheckResp = api.precheck(
            PrecheckRequestDto(
                mediaItems = listOf(
                    PrecheckMediaItemDto("PHOTO", 1024, "image/jpeg", "2026-12-14T14:20:01+08:00", null),
                ),
            ),
        )
        assertEquals(false, precheckResp.data?.passed)
        assertEquals("R02_PHOTO_MIN_INTERVAL_SEC", precheckResp.data?.warnings?.firstOrNull()?.code)
    }

    @Test
    fun recognizePlateAndDuplicateBlockedSubmitDecodeCleanly() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": "OK",
                  "message": "success",
                  "data": {
                    "recognized": true,
                    "degraded": false,
                    "bestPlate": "京AT0001",
                    "bestConfidence": 0.96,
                    "candidates": [
                      {
                        "plate": "京AT0001",
                        "confidence": 0.96,
                        "sourceFileIndex": 0,
                        "sourceFileName": "p1.jpg",
                        "mediaType": "PHOTO",
                        "keyframeIndex": null,
                        "timestampSec": null,
                        "bbox": {"x": 0.2, "y": 0.5, "w": 0.3, "h": 0.1},
                        "framePreviewBase64": null
                      }
                    ],
                    "sampledFrameCount": 1,
                    "truncated": false,
                    "message": "ok"
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "code": "OK",
                  "message": "success",
                  "data": {
                    "packageId": "9002",
                    "packageNo": "ZS202612149002",
                    "status": "DUPLICATE_BLOCKED",
                    "statusRemark": "30 分钟内同车牌同路段重复上报",
                    "isDuplicate": true,
                    "duplicateOfId": "9001"
                  }
                }
                """.trimIndent(),
            ),
        )

        val api = NetworkFactory.createApiService(NetworkFactory.createBareClient(), server.url("/").toString())
        val imgPart = MultipartBody.Part.createFormData(
            "files",
            "p1.jpg",
            byteArrayOf(1, 2, 3).toRequestBody("image/jpeg".toMediaType()),
        )
        val ocrResp = api.recognizePlate(listOf(imgPart))
        assertTrue(ocrResp.data?.recognized == true)
        assertEquals("京AT0001", ocrResp.data?.bestPlate)

        val submitResp = api.submitPackage(
            listOf(
                imgPart,
                MultipartBody.Part.createFormData("reportedPlate", "京AT0001"),
                MultipartBody.Part.createFormData("locationText", "北京市朝阳区建国路"),
            ),
        )
        assertEquals("DUPLICATE_BLOCKED", submitResp.data?.status)
        assertTrue(submitResp.data?.isDuplicate == true)
        assertEquals("9001", submitResp.data?.duplicateOfId)
    }

    @Test
    fun locationEndpointsAndDetailWithKeyframesDecodeCleanly() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": "OK",
                  "message": "success",
                  "data": {
                    "locationText": "北京市朝阳区建国路",
                    "districtCode": "110105",
                    "districtName": "朝阳区",
                    "city": "北京市",
                    "province": "北京市",
                    "source": "MOCK"
                  }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": "OK",
                  "message": "success",
                  "data": {
                    "packageId": "9001",
                    "packageNo": "ZS202612149001",
                    "reportedPlate": "京AT0001",
                    "detectedPlate": "京AT0001",
                    "locationText": "北京市朝阳区建国路",
                    "districtCode": "110105",
                    "gpsLng": 116.45821,
                    "gpsLat": 39.90874,
                    "status": "RETURNED_FOR_CORRECTION",
                    "isDuplicate": false,
                    "returnReason": "请补充清晰号牌与完整时间间隔",
                    "createdAt": "2026-12-14T14:21:18+08:00",
                    "updatedAt": "2026-12-14T14:25:00+08:00",
                    "mediaList": [
                      {
                        "id": "501",
                        "mediaType": "VIDEO",
                        "originalFilename": "v1.mp4",
                        "mimeType": "video/mp4",
                        "fileSize": 102400,
                        "durationSec": 14.2,
                        "accessUrl": "/api/v1/media/501?ticket=abc",
                        "keyframes": [
                          {"index": 0, "timestampSec": 0.5, "url": "/api/v1/media/501/keyframes/0?ticket=abc"},
                          {"index": 1, "timestampSec": 7.1, "url": "/api/v1/media/501/keyframes/1?ticket=abc"},
                          {"index": 2, "timestampSec": 13.7, "url": "/api/v1/media/501/keyframes/2?ticket=abc"}
                        ]
                      }
                    ],
                    "defects": [
                      {
                        "id": "701",
                        "defectCode": "R03_VIDEO_MIN_DURATION_SEC",
                        "defectName": "视频时长不足",
                        "severity": "HARD",
                        "detailMessage": "视频时长未超过 12 秒"
                      }
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val api = NetworkFactory.createApiService(NetworkFactory.createBareClient(), server.url("/").toString())
        val rev = api.reverseGeocode(116.45821, 39.90874)
        assertEquals("110105", rev.data?.districtCode)

        val detail = api.getPackageDetail("9001")
        assertEquals(3, detail.data?.mediaList?.firstOrNull()?.keyframes?.size)
        assertEquals("R03_VIDEO_MIN_DURATION_SEC", detail.data?.defects?.firstOrNull()?.defectCode)
    }
}
