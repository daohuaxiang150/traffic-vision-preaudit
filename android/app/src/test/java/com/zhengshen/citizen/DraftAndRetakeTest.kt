package com.zhengshen.citizen

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zhengshen.citizen.data.local.db.CitizenDatabase
import com.zhengshen.citizen.data.local.db.DraftMediaEntity
import com.zhengshen.citizen.data.local.db.DraftPackageEntity
import com.zhengshen.citizen.data.local.db.DraftSyncStatus
import com.zhengshen.citizen.data.local.db.RegionTreeCacheEntity
import com.zhengshen.citizen.ui.components.CaptureModeUi
import com.zhengshen.citizen.ui.viewmodel.RetakePlanner
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DraftAndRetakeTest {
    private lateinit var db: CitizenDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            CitizenDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun roomDraftAndRegionCacheRoundTripCleanly() = runTest {
        val now = System.currentTimeMillis()
        val draft = DraftPackageEntity(
            draftId = "draft-1",
            reportedPlate = "京AT0001",
            locationText = "北京市朝阳区建国路",
            districtCode = "110105",
            regionLabel = "北京市 · 朝阳区",
            gpsLng = 116.45821,
            gpsLat = 39.90874,
            description = "",
            syncStatus = DraftSyncStatus.PENDING_UPLOAD,
            lastError = null,
            createdAtMs = now,
            updatedAtMs = now,
        )
        val media = listOf(
            DraftMediaEntity(
                mediaId = "m1",
                draftId = "draft-1",
                filePath = "/tmp/p1.jpg",
                fileName = "p1.jpg",
                mediaType = "PHOTO",
                mimeType = "image/jpeg",
                fileSizeBytes = 2048,
                sha256 = "abc123",
                captureTimeIso = "2026-12-14T14:20:01+08:00",
                durationSec = null,
                gpsLng = 116.45821,
                gpsLat = 39.90874,
                sortOrder = 0,
            ),
        )
        db.draftDao().saveDraftWithMedia(draft, media)

        val pending = db.draftDao().listPendingUploads()
        assertEquals(1, pending.size)
        assertEquals(1, pending.first().media.size)
        assertEquals("京AT0001", pending.first().draft.reportedPlate)

        db.draftDao().deleteDraftCascade("draft-1")
        assertNull(db.draftDao().getDraftById("draft-1"))

        db.regionCacheDao().saveTreeCache(RegionTreeCacheEntity("NATIONAL_TREE", "[]", now))
        assertEquals("[]", db.regionCacheDao().getTreeCache()?.treeJson)
    }

    @Test
    fun retakePlannerMapsDefectsToTargetedCaptureMode() {
        val videoPreset = RetakePlanner.planFromDefects(listOf("R03_VIDEO_MIN_DURATION_SEC"))
        assertEquals(CaptureModeUi.SHORT_VIDEO, videoPreset.mode)

        val photoPreset = RetakePlanner.planFromDefects(listOf("R02_PHOTO_MIN_INTERVAL_SEC"))
        assertEquals(CaptureModeUi.DUAL_PHOTO, photoPreset.mode)

        val driftPreset = RetakePlanner.planFromDefects(listOf("R06_GPS_DRIFT_EXCEEDED"))
        assertEquals(CaptureModeUi.DUAL_PHOTO, driftPreset.mode)
    }
}
