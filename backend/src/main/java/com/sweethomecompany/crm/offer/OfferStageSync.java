package com.sweethomecompany.crm.offer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sweethomecompany.crm.audit.AuditAction;
import com.sweethomecompany.crm.audit.AuditLogService;
import com.sweethomecompany.crm.deal.Deal;
import com.sweethomecompany.crm.deal.DealRepository;
import com.sweethomecompany.crm.deal.DealStage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The one place the offer-status -> deal-stage table lives (Phase 5 design
 * §5). The sync is one-way: offers move deals, manual deal-stage changes
 * never touch the offer. Callers run inside the offer save's transaction.
 */
@Component
public class OfferStageSync {

    private final DealRepository dealRepository;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final UUID defaultAgencyId;

    public OfferStageSync(
            DealRepository dealRepository,
            AuditLogService auditLogService,
            ObjectMapper objectMapper,
            @Value("${app.default-agency-id}") UUID defaultAgencyId) {
        this.dealRepository = dealRepository;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.defaultAgencyId = defaultAgencyId;
    }

    /** Empty for REJECTED/WITHDRAWN: an exit leaves the deal's stage alone. */
    public static Optional<DealStage> stageFor(OfferStatus status) {
        return switch (status) {
            case SUBMITTED -> Optional.of(DealStage.OFFER_MADE);
            case COUNTERED -> Optional.of(DealStage.NEGOTIATION);
            case ACCEPTED, UNDER_CONDITIONS, NOTARY_SCHEDULED -> Optional.of(DealStage.UNDER_CONTRACT);
            case COMPLETED -> Optional.of(DealStage.CLOSED_WON);
            case REJECTED, WITHDRAWN -> Optional.empty();
        };
    }

    /**
     * Moves the deal to the stage newStatus maps to, from any current stage
     * (COLD/CLOSED_LOST included - their reason/marked-by fields are left in
     * place as history). No-op when the status maps to nothing or the deal
     * is already there.
     */
    public void apply(Deal deal, OfferStatus newStatus, UUID actorId) {
        Optional<DealStage> target = stageFor(newStatus);
        if (target.isEmpty() || target.get() == deal.getStage()) {
            return;
        }
        DealStage from = deal.getStage();
        deal.setStage(target.get());
        deal.setUpdatedAt(Instant.now());
        dealRepository.save(deal);

        Map<String, Object> stageChange = new LinkedHashMap<>();
        stageChange.put("from", from);
        stageChange.put("to", target.get());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("stage", stageChange);
        detail.put("triggeredBy", "OFFER");
        auditLogService.log(defaultAgencyId, actorId, AuditAction.UPDATE, "DEAL", deal.getId(), toJson(detail));
    }

    private String toJson(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
