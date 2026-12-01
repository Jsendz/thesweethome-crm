package com.sweethomecompany.crm.offer;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * amount is required (> 0). submittedDate defaults to today in
 * Europe/Andorra when omitted. Status is always SUBMITTED on create and
 * currency always EUR, so neither is accepted here.
 */
public record CreateOfferRequest(
        BigDecimal amount,
        LocalDate submittedDate,
        String conditions,
        String notes) {
}
