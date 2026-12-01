package com.sweethomecompany.crm.offer;

import java.util.EnumSet;

public enum OfferStatus {
    SUBMITTED,
    COUNTERED,
    ACCEPTED,
    UNDER_CONDITIONS,
    NOTARY_SCHEDULED,
    COMPLETED,
    REJECTED,
    WITHDRAWN;

    private static final EnumSet<OfferStatus> EXITS = EnumSet.of(REJECTED, WITHDRAWN);
    private static final EnumSet<OfferStatus> ACCEPTED_OR_LATER =
            EnumSet.of(ACCEPTED, UNDER_CONDITIONS, NOTARY_SCHEDULED, COMPLETED);

    /** REJECTED or WITHDRAWN: the pipeline's two exits, each requiring a reason. */
    public boolean isExit() {
        return EXITS.contains(this);
    }

    /** Once an offer is here it can no longer be rejected or withdrawn. */
    public boolean isAcceptedOrLater() {
        return ACCEPTED_OR_LATER.contains(this);
    }
}
