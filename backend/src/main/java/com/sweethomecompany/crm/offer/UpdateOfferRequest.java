package com.sweethomecompany.crm.offer;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Every field is optional: omitting a field means "leave it unchanged",
 * same PATCH semantics as UpdateDealRequest. status gets special handling
 * in OfferController.update - see the controller for the reason/notary
 * date/counter amount rules and resubmission.
 */
public record UpdateOfferRequest(
        BigDecimal amount,
        BigDecimal counterAmount,
        OfferStatus status,
        String statusReason,
        LocalDate submittedDate,
        LocalDate notaryDate,
        String conditions,
        String notes) {
}
