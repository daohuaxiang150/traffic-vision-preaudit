package com.zhengshen.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("preaudit_opinion")
public class PreauditOpinion {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long packageId;
    private String summaryText;
    private String reasoningMarkdown;
    private String citedClausesJson;
    private String generationMode;
    private Boolean guardTriggered;
    private String officerRevisedText;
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

    public String getSummaryText() {
        return summaryText;
    }

    public void setSummaryText(String summaryText) {
        this.summaryText = summaryText;
    }

    public String getReasoningMarkdown() {
        return reasoningMarkdown;
    }

    public void setReasoningMarkdown(String reasoningMarkdown) {
        this.reasoningMarkdown = reasoningMarkdown;
    }

    public String getCitedClausesJson() {
        return citedClausesJson;
    }

    public void setCitedClausesJson(String citedClausesJson) {
        this.citedClausesJson = citedClausesJson;
    }

    public String getGenerationMode() {
        return generationMode;
    }

    public void setGenerationMode(String generationMode) {
        this.generationMode = generationMode;
    }

    public Boolean getGuardTriggered() {
        return guardTriggered;
    }

    public void setGuardTriggered(Boolean guardTriggered) {
        this.guardTriggered = guardTriggered;
    }

    public String getOfficerRevisedText() {
        return officerRevisedText;
    }

    public void setOfficerRevisedText(String officerRevisedText) {
        this.officerRevisedText = officerRevisedText;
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
