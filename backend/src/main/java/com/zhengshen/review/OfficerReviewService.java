package com.zhengshen.review;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.compliance.ComplianceOutputGuard;
import com.zhengshen.common.compliance.ComplianceOutputGuard.GuardResult;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.DefectSource;
import com.zhengshen.common.enums.FinalDecision;
import com.zhengshen.common.enums.GenerationMode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.ReviewAction;
import com.zhengshen.common.enums.SystemSuggestion;
import com.zhengshen.common.enums.UserRole;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.PreauditOpinion;
import com.zhengshen.entity.ReviewSignoffLog;
import com.zhengshen.entity.SysUser;
import com.zhengshen.evidence.dto.DefectBboxItemDto;
import com.zhengshen.evidence.dto.KeyframeItemDto;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.PreauditOpinionMapper;
import com.zhengshen.mapper.ReviewSignoffLogMapper;
import com.zhengshen.mapper.SysUserMapper;
import com.zhengshen.media.KeyframeRecord;
import com.zhengshen.queue.PriorityQueueService;
import com.zhengshen.review.dto.ReviewDtos.CitedClauseRefDto;
import com.zhengshen.review.dto.ReviewDtos.OfficerDefectItem;
import com.zhengshen.review.dto.ReviewDtos.OfficerMediaItem;
import com.zhengshen.review.dto.ReviewDtos.OfficerPersonalStats;
import com.zhengshen.review.dto.ReviewDtos.OfficerReviewDetail;
import com.zhengshen.review.dto.ReviewDtos.PreauditOpinionItem;
import com.zhengshen.review.dto.ReviewDtos.ReviewSignoffLogItem;
import com.zhengshen.review.dto.ReviewDtos.SignoffRequest;
import com.zhengshen.review.dto.ReviewDtos.SignoffResponse;
import com.zhengshen.review.dto.ReviewDtos.VisionAnnotationItemDto;
import com.zhengshen.security.AuthenticatedUser;
import com.zhengshen.security.MediaTicketProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

@Service
public class OfficerReviewService {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Logger log = LoggerFactory.getLogger(OfficerReviewService.class);

    private final EvidencePackageMapper evidencePackageMapper;
    private final EvidenceMediaMapper evidenceMediaMapper;
    private final PreauditDefectMapper preauditDefectMapper;
    private final PreauditOpinionMapper preauditOpinionMapper;
    private final ReviewSignoffLogMapper reviewSignoffLogMapper;
    private final SysUserMapper sysUserMapper;
    private final MediaTicketProvider mediaTicketProvider;
    private final PriorityQueueService priorityQueueService;
    private final ComplianceOutputGuard complianceOutputGuard;
    private final TransactionTemplate requiresNewTxTemplate;
    private final JsonMapper jsonMapper;

    public OfficerReviewService(
            EvidencePackageMapper evidencePackageMapper,
            EvidenceMediaMapper evidenceMediaMapper,
            PreauditDefectMapper preauditDefectMapper,
            PreauditOpinionMapper preauditOpinionMapper,
            ReviewSignoffLogMapper reviewSignoffLogMapper,
            SysUserMapper sysUserMapper,
            MediaTicketProvider mediaTicketProvider,
            PriorityQueueService priorityQueueService,
            ComplianceOutputGuard complianceOutputGuard,
            PlatformTransactionManager transactionManager,
            JsonMapper jsonMapper
    ) {
        this.evidencePackageMapper = evidencePackageMapper;
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.preauditDefectMapper = preauditDefectMapper;
        this.preauditOpinionMapper = preauditOpinionMapper;
        this.reviewSignoffLogMapper = reviewSignoffLogMapper;
        this.sysUserMapper = sysUserMapper;
        this.mediaTicketProvider = mediaTicketProvider;
        this.priorityQueueService = priorityQueueService;
        this.complianceOutputGuard = complianceOutputGuard;
        this.requiresNewTxTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTxTemplate.setReadOnly(true);
        this.jsonMapper = jsonMapper;
    }

    public OfficerReviewDetail getReviewDetail(Long packageId, AuthenticatedUser currentUser) {
        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }

        List<EvidenceMedia> mediaEntities = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .eq(EvidenceMedia::getPackageId, packageId)
                        .orderByAsc(EvidenceMedia::getId)
        );
        List<OfficerMediaItem> mediaList = mediaEntities.stream()
                .map(m -> toOfficerMediaItem(m, currentUser))
                .toList();

        List<PreauditDefect> defectEntities = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>()
                        .eq(PreauditDefect::getPackageId, packageId)
                        .orderByAsc(PreauditDefect::getId)
        );
        List<OfficerDefectItem> defects = defectEntities.stream()
                .map(this::toOfficerDefectItem)
                .toList();

        PreauditOpinion opinionEntity = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>()
                        .eq(PreauditOpinion::getPackageId, packageId)
                        .last("LIMIT 1")
        );
        PreauditOpinionItem opinion = opinionEntity != null ? toPreauditOpinionItem(opinionEntity) : null;

        List<ReviewSignoffLog> logEntities = reviewSignoffLogMapper.selectList(
                new LambdaQueryWrapper<ReviewSignoffLog>()
                        .eq(ReviewSignoffLog::getPackageId, packageId)
                        .orderByDesc(ReviewSignoffLog::getOperatedAt)
                        .orderByDesc(ReviewSignoffLog::getId)
        );
        List<ReviewSignoffLogItem> signoffLogs = logEntities.stream()
                .map(this::toLogItem)
                .toList();

        return new OfficerReviewDetail(
                pkg.getId(),
                pkg.getPackageNo(),
                pkg.getReporterId(),
                pkg.getReportedPlate(),
                pkg.getDetectedPlate(),
                pkg.getLocationText(),
                pkg.getDistrictCode(),
                pkg.getGpsLng(),
                pkg.getGpsLat(),
                pkg.getCaptureStartTime(),
                pkg.getCaptureEndTime(),
                pkg.getDescription(),
                PackageStatus.valueOf(pkg.getStatus()),
                pkg.getStatusRemark(),
                Boolean.TRUE.equals(pkg.getIsDuplicate()),
                pkg.getDuplicateOfId(),
                pkg.getPackageHash(),
                pkg.getCompletenessScore(),
                pkg.getDefectPenalty(),
                pkg.getVisionConfidence(),
                pkg.getHotspotScore(),
                pkg.getReviewValueScore(),
                pkg.getQueueTier() != null ? QueueTier.valueOf(pkg.getQueueTier()) : null,
                pkg.getSystemSuggestion() != null ? SystemSuggestion.valueOf(pkg.getSystemSuggestion()) : null,
                Boolean.TRUE.equals(pkg.getAiDegraded()),
                pkg.getAssignedOfficerId(),
                pkg.getClaimedAt(),
                pkg.getFinalDecision() != null ? FinalDecision.valueOf(pkg.getFinalDecision()) : null,
                pkg.getFinalOfficerId(),
                pkg.getSignedAt(),
                pkg.getVersion(),
                pkg.getCreatedAt(),
                pkg.getUpdatedAt(),
                mediaList,
                defects,
                opinion,
                signoffLogs
        );
    }

    @Transactional
    public SignoffResponse signoffPackage(
            Long packageId,
            SignoffRequest request,
            AuthenticatedUser currentUser,
            String clientIp
    ) {
        if (currentUser == null || currentUser.role() != UserRole.ROLE_OFFICER) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅具备执勤资格的审核民警可执行人工终审签发");
        }
        SysUser officer = sysUserMapper.selectById(currentUser.id());
        if (officer == null
                || !"ACTIVE".equals(officer.getStatus())
                || !UserRole.ROLE_OFFICER.name().equals(officer.getRole())
                || officer.getBadgeNo() == null
                || officer.getBadgeNo().isBlank()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "审核民警警号缺失或账号无效，严禁执行终审签发");
        }

        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        if (!PackageStatus.REVIEWING.name().equals(pkg.getStatus())) {
            throw new BusinessException(ErrorCode.STATE_CONFLICT, "当前案件未处于本人复核中(REVIEWING)状态或已完成终审");
        }
        if (pkg.getAssignedOfficerId() == null || !pkg.getAssignedOfficerId().equals(officer.getId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅当前本人持单的审核民警可执行终审签发");
        }

        FinalDecision decision = request.decision();
        String trimmedRevised = request.revisedOpinionText() != null ? request.revisedOpinionText().trim() : "";
        if ((decision == FinalDecision.RETURNED_FOR_CORRECTION || decision == FinalDecision.REJECTED)
                && trimmedRevised.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "退回补正或不予采纳时必须填写明确的复核意见说明");
        }

        if (!pkg.getVersion().equals(request.version())) {
            throw new BusinessException(ErrorCode.OPTIMISTIC_LOCK_FAILED, "案件版本号冲突，请刷新页面后重试");
        }

        PackageStatus targetStatus = switch (decision) {
            case ADOPTED -> PackageStatus.ADOPTED;
            case RETURNED_FOR_CORRECTION -> PackageStatus.RETURNED_FOR_CORRECTION;
            case REJECTED -> PackageStatus.REJECTED;
        };

        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        EvidencePackage updateEntity = new EvidencePackage();
        updateEntity.setId(pkg.getId());
        updateEntity.setStatus(targetStatus.name());
        updateEntity.setFinalDecision(decision.name());
        updateEntity.setFinalOfficerId(officer.getId());
        updateEntity.setSignedAt(now);
        updateEntity.setVersion(request.version());

        int rows = evidencePackageMapper.update(
                updateEntity,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, pkg.getId())
                        .eq(EvidencePackage::getStatus, PackageStatus.REVIEWING.name())
                        .eq(EvidencePackage::getAssignedOfficerId, officer.getId())
        );
        if (rows == 0) {
            EvidencePackage latest = requiresNewTxTemplate.execute(
                    status -> evidencePackageMapper.selectById(packageId)
            );
            if (latest != null && !PackageStatus.REVIEWING.name().equals(latest.getStatus())) {
                throw new BusinessException(ErrorCode.STATE_CONFLICT, "案件状态已变更，无法重复终审");
            }
            throw new BusinessException(ErrorCode.OPTIMISTIC_LOCK_FAILED, "并发冲突，请刷新后重试");
        }

        PreauditOpinion existingOpinion = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>()
                        .eq(PreauditOpinion::getPackageId, packageId)
                        .last("LIMIT 1")
        );
        if (!trimmedRevised.isEmpty()) {
            if (existingOpinion != null) {
                existingOpinion.setOfficerRevisedText(trimmedRevised);
                preauditOpinionMapper.updateById(existingOpinion);
            } else {
                GuardResult guarded = complianceOutputGuard.inspectAndGuard(trimmedRevised);
                PreauditOpinion createdOpinion = new PreauditOpinion();
                createdOpinion.setPackageId(packageId);
                createdOpinion.setSummaryText(guarded.safeText());
                createdOpinion.setReasoningMarkdown(guarded.safeText());
                createdOpinion.setCitedClausesJson("[]");
                createdOpinion.setGenerationMode(GenerationMode.BACKEND_FALLBACK.name());
                createdOpinion.setGuardTriggered(guarded.guardTriggered());
                createdOpinion.setOfficerRevisedText(trimmedRevised);
                preauditOpinionMapper.insert(createdOpinion);
            }
        }

        String opinionSnapshot = !trimmedRevised.isEmpty()
                ? trimmedRevised
                : (existingOpinion != null ? existingOpinion.getSummaryText() : null);

        ReviewSignoffLog signoffLog = new ReviewSignoffLog();
        signoffLog.setPackageId(pkg.getId());
        signoffLog.setOfficerId(officer.getId());
        signoffLog.setOfficerName(officer.getRealName());
        signoffLog.setOfficerBadgeNo(officer.getBadgeNo());
        signoffLog.setAction(ReviewAction.SIGN_OFF.name());
        signoffLog.setDecision(decision.name());
        signoffLog.setOpinionSnapshot(opinionSnapshot);
        signoffLog.setEvidenceHashSnapshot(pkg.getPackageHash());
        signoffLog.setClientIp(clientIp);
        signoffLog.setOperatedAt(now);
        reviewSignoffLogMapper.insert(signoffLog);

        Long committedPackageId = pkg.getId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    priorityQueueService.removeFromAllTiers(committedPackageId);
                }
            });
        } else {
            priorityQueueService.removeFromAllTiers(committedPackageId);
        }

        return new SignoffResponse(
                pkg.getId(),
                pkg.getPackageNo(),
                targetStatus,
                decision,
                officer.getId(),
                now,
                updateEntity.getVersion(),
                signoffLog.getId()
        );
    }

    public PageResult<ReviewSignoffLogItem> listSignoffLogs(
            int page,
            int size,
            Long packageId,
            Long officerId,
            ReviewAction action,
            FinalDecision decision
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));

        LambdaQueryWrapper<ReviewSignoffLog> wrapper = new LambdaQueryWrapper<>();
        if (packageId != null) {
            wrapper.eq(ReviewSignoffLog::getPackageId, packageId);
        }
        if (officerId != null) {
            wrapper.eq(ReviewSignoffLog::getOfficerId, officerId);
        }
        if (action != null) {
            wrapper.eq(ReviewSignoffLog::getAction, action.name());
        }
        if (decision != null) {
            wrapper.eq(ReviewSignoffLog::getDecision, decision.name());
        }
        wrapper.orderByDesc(ReviewSignoffLog::getOperatedAt)
                .orderByDesc(ReviewSignoffLog::getId);

        Page<ReviewSignoffLog> mpPage = reviewSignoffLogMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<ReviewSignoffLogItem> records = mpPage.getRecords().stream()
                .map(this::toLogItem)
                .toList();
        return new PageResult<>(records, mpPage.getTotal(), safePage, safeSize);
    }

    public OfficerPersonalStats getMyReviewStats(int days, AuthenticatedUser currentUser) {
        if (days < 1 || days > 365) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "统计天数范围须在 1 至 365 天之间");
        }
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        LocalDateTime windowStart = now.minusDays(days);
        LocalDateTime todayStart = LocalDate.now(SHANGHAI_ZONE).atStartOfDay();

        List<EvidencePackage> signedInWindow = evidencePackageMapper.selectList(
                new LambdaQueryWrapper<EvidencePackage>()
                        .select(
                                EvidencePackage::getFinalDecision,
                                EvidencePackage::getClaimedAt,
                                EvidencePackage::getSignedAt
                        )
                        .eq(EvidencePackage::getFinalOfficerId, currentUser.id())
                        .ge(EvidencePackage::getSignedAt, windowStart)
        );

        int totalSigned = signedInWindow.size();
        int adoptedCount = 0;
        int returnedCount = 0;
        int rejectedCount = 0;
        int todaySignedCount = 0;
        long totalReviewMillis = 0L;
        int durationSampleCount = 0;

        for (EvidencePackage p : signedInWindow) {
            if (FinalDecision.ADOPTED.name().equals(p.getFinalDecision())) {
                adoptedCount++;
            } else if (FinalDecision.RETURNED_FOR_CORRECTION.name().equals(p.getFinalDecision())) {
                returnedCount++;
            } else if (FinalDecision.REJECTED.name().equals(p.getFinalDecision())) {
                rejectedCount++;
            }
            if (p.getSignedAt() != null && !p.getSignedAt().isBefore(todayStart)) {
                todaySignedCount++;
            }
            if (p.getClaimedAt() != null && p.getSignedAt() != null && !p.getSignedAt().isBefore(p.getClaimedAt())) {
                totalReviewMillis += Duration.between(p.getClaimedAt(), p.getSignedAt()).toMillis();
                durationSampleCount++;
            }
        }

        Long reviewingCountLong = evidencePackageMapper.selectCount(
                new LambdaQueryWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getStatus, PackageStatus.REVIEWING.name())
                        .eq(EvidencePackage::getAssignedOfficerId, currentUser.id())
        );
        int reviewingCount = reviewingCountLong == null ? 0 : reviewingCountLong.intValue();

        BigDecimal avgReviewMinutes = durationSampleCount == 0
                ? new BigDecimal("0.00")
                : BigDecimal.valueOf(totalReviewMillis)
                        .divide(
                                BigDecimal.valueOf(60_000L).multiply(BigDecimal.valueOf(durationSampleCount)),
                                2,
                                RoundingMode.HALF_UP
                        );

        return new OfficerPersonalStats(
                totalSigned,
                adoptedCount,
                returnedCount,
                rejectedCount,
                reviewingCount,
                todaySignedCount,
                avgReviewMinutes
        );
    }

    private OfficerMediaItem toOfficerMediaItem(EvidenceMedia media, AuthenticatedUser currentUser) {
        String ticket = mediaTicketProvider.issueTicket(media.getId(), currentUser.id(), currentUser.role());
        String accessUrl = "/api/v1/media/" + media.getId() + "?ticket=" + ticket;

        List<KeyframeItemDto> keyframes = List.of();
        if (media.getKeyframesJson() != null && !media.getKeyframesJson().isBlank()) {
            try {
                List<KeyframeRecord> parsed = jsonMapper.readValue(media.getKeyframesJson(), new TypeReference<>() {
                });
                keyframes = parsed.stream()
                        .map(kf -> new KeyframeItemDto(
                                kf.index(),
                                kf.timestampSec(),
                                "/api/v1/media/" + media.getId() + "/keyframes/" + kf.index() + "?ticket=" + ticket
                        ))
                        .toList();
            } catch (Exception ex) {
                log.debug("Failed to parse keyframesJson for media {}: {}", media.getId(), ex.getMessage());
            }
        }

        List<VisionAnnotationItemDto> annotations = List.of();
        if (media.getVisionAnnotationsJson() != null && !media.getVisionAnnotationsJson().isBlank()) {
            annotations = parseVisionAnnotations(media.getVisionAnnotationsJson());
        }

        return new OfficerMediaItem(
                media.getId(),
                MediaType.valueOf(media.getMediaType()),
                media.getOriginalFilename(),
                media.getMimeType(),
                media.getFileSize(),
                media.getSha256Hash(),
                media.getWidth(),
                media.getHeight(),
                media.getDurationSec(),
                media.getExifCaptureTime(),
                media.getExifGpsLng(),
                media.getExifGpsLat(),
                media.getCameraModel(),
                accessUrl,
                keyframes,
                annotations
        );
    }

    private List<VisionAnnotationItemDto> parseVisionAnnotations(String rawJson) {
        try {
            JsonNode arrayNode = jsonMapper.readTree(rawJson);
            if (arrayNode == null || !arrayNode.isArray()) {
                return List.of();
            }
            List<VisionAnnotationItemDto> out = new ArrayList<>();
            for (JsonNode item : arrayNode) {
                Integer kfIndex = null;
                if (item.has("keyframeIndex") && !item.get("keyframeIndex").isNull()) {
                    kfIndex = item.get("keyframeIndex").asInt();
                } else if (item.has("keyframe_index") && !item.get("keyframe_index").isNull()) {
                    kfIndex = item.get("keyframe_index").asInt();
                }
                out.add(new VisionAnnotationItemDto(
                        item.path("x").asDouble(0.0),
                        item.path("y").asDouble(0.0),
                        item.path("w").asDouble(0.0),
                        item.path("h").asDouble(0.0),
                        item.path("label").asString(""),
                        item.path("category").asString("VEHICLE"),
                        item.path("confidence").asDouble(0.0),
                        kfIndex
                ));
            }
            return out;
        } catch (Exception ex) {
            log.debug("Failed to parse visionAnnotationsJson: {}", ex.getMessage());
            return List.of();
        }
    }

    private OfficerDefectItem toOfficerDefectItem(PreauditDefect defect) {
        DefectBboxItemDto bbox = null;
        if (defect.getBboxJson() != null && !defect.getBboxJson().isBlank()) {
            bbox = parseDefectBbox(defect.getBboxJson());
        }
        return new OfficerDefectItem(
                defect.getId(),
                defect.getMediaId(),
                DefectCode.valueOf(defect.getDefectCode()),
                defect.getDefectName(),
                DefectSeverity.valueOf(defect.getSeverity()),
                DefectSource.valueOf(defect.getSource()),
                defect.getRuleBasis(),
                defect.getDetailMessage(),
                bbox,
                defect.getConfidence()
        );
    }

    private DefectBboxItemDto parseDefectBbox(String rawJson) {
        try {
            JsonNode node = jsonMapper.readTree(rawJson);
            if (node == null || node.isNull() || !node.isObject()) {
                return null;
            }
            Integer kfIndex = null;
            if (node.has("keyframeIndex") && !node.get("keyframeIndex").isNull()) {
                kfIndex = node.get("keyframeIndex").asInt();
            } else if (node.has("keyframe_index") && !node.get("keyframe_index").isNull()) {
                kfIndex = node.get("keyframe_index").asInt();
            }
            return new DefectBboxItemDto(
                    node.path("x").asDouble(0.0),
                    node.path("y").asDouble(0.0),
                    node.path("w").asDouble(0.0),
                    node.path("h").asDouble(0.0),
                    node.path("label").asString(""),
                    kfIndex
            );
        } catch (Exception ex) {
            log.debug("Failed to parse bboxJson: {}", ex.getMessage());
            return null;
        }
    }

    private PreauditOpinionItem toPreauditOpinionItem(PreauditOpinion opinion) {
        List<CitedClauseRefDto> citedClauses = List.of();
        if (opinion.getCitedClausesJson() != null && !opinion.getCitedClausesJson().isBlank()) {
            try {
                JsonNode arrayNode = jsonMapper.readTree(opinion.getCitedClausesJson());
                if (arrayNode != null && arrayNode.isArray()) {
                    List<CitedClauseRefDto> list = new ArrayList<>();
                    for (JsonNode c : arrayNode) {
                        String clauseCode = c.has("clauseCode")
                                ? c.path("clauseCode").asString("")
                                : c.path("clause_code").asString("");
                        String regulationName = c.has("regulationName")
                                ? c.path("regulationName").asString("")
                                : c.path("regulation_name").asString("");
                        String articleNo = c.has("articleNo")
                                ? c.path("articleNo").asString("")
                                : c.path("article_no").asString("");
                        list.add(new CitedClauseRefDto(clauseCode, regulationName, articleNo));
                    }
                    citedClauses = list;
                }
            } catch (Exception ex) {
                log.debug("Failed to parse citedClausesJson for package {}: {}", opinion.getPackageId(), ex.getMessage());
            }
        }
        return new PreauditOpinionItem(
                opinion.getSummaryText(),
                opinion.getReasoningMarkdown(),
                citedClauses,
                GenerationMode.valueOf(opinion.getGenerationMode()),
                Boolean.TRUE.equals(opinion.getGuardTriggered()),
                opinion.getOfficerRevisedText()
        );
    }

    private ReviewSignoffLogItem toLogItem(ReviewSignoffLog log) {
        return new ReviewSignoffLogItem(
                log.getId(),
                log.getPackageId(),
                log.getOfficerId(),
                log.getOfficerName(),
                log.getOfficerBadgeNo(),
                ReviewAction.valueOf(log.getAction()),
                log.getDecision() != null ? FinalDecision.valueOf(log.getDecision()) : null,
                log.getOpinionSnapshot(),
                log.getEvidenceHashSnapshot(),
                log.getClientIp(),
                log.getOperatedAt()
        );
    }
}
