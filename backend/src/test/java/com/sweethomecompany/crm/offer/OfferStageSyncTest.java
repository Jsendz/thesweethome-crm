package com.sweethomecompany.crm.offer;

import com.sweethomecompany.crm.deal.DealStage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.sweethomecompany.crm.offer.OfferStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class OfferStageSyncTest {

    @Test
    void submittedMapsToOfferMade() {
        assertThat(OfferStageSync.stageFor(SUBMITTED)).contains(DealStage.OFFER_MADE);
    }

    @Test
    void counteredMapsToNegotiation() {
        assertThat(OfferStageSync.stageFor(COUNTERED)).contains(DealStage.NEGOTIATION);
    }

    @Test
    void acceptedThroughNotaryMapToUnderContract() {
        for (OfferStatus s : List.of(ACCEPTED, UNDER_CONDITIONS, NOTARY_SCHEDULED)) {
            assertThat(OfferStageSync.stageFor(s)).contains(DealStage.UNDER_CONTRACT);
        }
    }

    @Test
    void completedMapsToClosedWon() {
        assertThat(OfferStageSync.stageFor(COMPLETED)).contains(DealStage.CLOSED_WON);
    }

    @Test
    void exitsLeaveTheStageAlone() {
        assertThat(OfferStageSync.stageFor(REJECTED)).isEmpty();
        assertThat(OfferStageSync.stageFor(WITHDRAWN)).isEmpty();
    }
}
