package com.zhengshen.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("evidence_media")
public class EvidenceMedia {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long packageId;
    private String mediaType;
    private String originalFilename;
    private String storageKey;
    private String mimeType;
    private Long fileSize;
    private String sha256Hash;
    private Integer width;
    private Integer height;
    private BigDecimal durationSec;
    private LocalDateTime exifCaptureTime;
    private BigDecimal exifGpsLng;
    private BigDecimal exifGpsLat;
    private String cameraModel;
    private String exifRawJson;
    private String keyframesJson;
    private String visionAnnotationsJson;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getPackageId() {
        return packageId;
    }

    public void setPackageId(Long packageId) {
        this.packageId = packageId;
    }

    public String getMediaType() {
        return mediaType;
    }

    public void setMediaType(String mediaType) {
        this.mediaType = mediaType;
    }

    public String getOriginalFilename() {
        return originalFilename;
    }

    public void setOriginalFilename(String originalFilename) {
        this.originalFilename = originalFilename;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public void setStorageKey(String storageKey) {
        this.storageKey = storageKey;
    }

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public Long getFileSize() {
        return fileSize;
    }

    public void setFileSize(Long fileSize) {
        this.fileSize = fileSize;
    }

    public String getSha256Hash() {
        return sha256Hash;
    }

    public void setSha256Hash(String sha256Hash) {
        this.sha256Hash = sha256Hash;
    }

    public Integer getWidth() {
        return width;
    }

    public void setWidth(Integer width) {
        this.width = width;
    }

    public Integer getHeight() {
        return height;
    }

    public void setHeight(Integer height) {
        this.height = height;
    }

    public BigDecimal getDurationSec() {
        return durationSec;
    }

    public void setDurationSec(BigDecimal durationSec) {
        this.durationSec = durationSec;
    }

    public LocalDateTime getExifCaptureTime() {
        return exifCaptureTime;
    }

    public void setExifCaptureTime(LocalDateTime exifCaptureTime) {
        this.exifCaptureTime = exifCaptureTime;
    }

    public BigDecimal getExifGpsLng() {
        return exifGpsLng;
    }

    public void setExifGpsLng(BigDecimal exifGpsLng) {
        this.exifGpsLng = exifGpsLng;
    }

    public BigDecimal getExifGpsLat() {
        return exifGpsLat;
    }

    public void setExifGpsLat(BigDecimal exifGpsLat) {
        this.exifGpsLat = exifGpsLat;
    }

    public String getCameraModel() {
        return cameraModel;
    }

    public void setCameraModel(String cameraModel) {
        this.cameraModel = cameraModel;
    }

    public String getExifRawJson() {
        return exifRawJson;
    }

    public void setExifRawJson(String exifRawJson) {
        this.exifRawJson = exifRawJson;
    }

    public String getKeyframesJson() {
        return keyframesJson;
    }

    public void setKeyframesJson(String keyframesJson) {
        this.keyframesJson = keyframesJson;
    }

    public String getVisionAnnotationsJson() {
        return visionAnnotationsJson;
    }

    public void setVisionAnnotationsJson(String visionAnnotationsJson) {
        this.visionAnnotationsJson = visionAnnotationsJson;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
