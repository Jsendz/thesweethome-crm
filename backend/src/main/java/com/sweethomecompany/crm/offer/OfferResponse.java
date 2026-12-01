package com.sweethomecompany.crm.offer;

import com.sweethomecompany.crm.property.Property;
import com.sweethomecompany.crm.user.AppUser;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record OfferResponse(
        UUID id,
        UUID dealId,
        BigDecimal amount,
        BigDecimal counterAmount,
        String currency,
        OfferStatus status,
        String statusReason,
        LocalDate submittedDate,
        LocalDate notaryDate,
        String conditions,
        String notes,
        UUID createdByUserId,
        String createdByUserFullName,
        BigDecimal propertyAskingPrice,
        Instant createdAt,
        Instant updatedAt) {

    // propertyOrNull is the deal's *current* property, so the asking price
    // follows the deal if its property is changed after the offer is logged.
    public static OfferResponse from(Offer offer, AppUser createdBy, Property propertyOrNull) {
        return new OfferResponse(
                offer.getId(),
                offer.getDealId(),
                offer.getAmount(),
                offer.getCounterAmount(),
                offer.getCurrency(),
                offer.getStatus(),
                offer.getStatusReason(),
                offer.getSubmittedDate(),
                offer.getNotaryDate(),
                offer.getConditions(),
                offer.getNotes(),
                offer.getCreatedByUserId(),
                createdBy.getFullName(),
                propertyOrNull != null ? propertyOrNull.getPrice() : null,
                offer.getCreatedAt(),
                offer.getUpdatedAt());
    }
}
