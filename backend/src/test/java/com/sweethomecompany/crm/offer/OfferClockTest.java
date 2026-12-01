package com.sweethomecompany.crm.offer;

import com.sweethomecompany.crm.contact.ContactRepository;
import com.sweethomecompany.crm.deal.DealRepository;
import com.sweethomecompany.crm.offer.OfferTestSupport.Session;
import com.sweethomecompany.crm.property.PropertyRepository;
import com.sweethomecompany.crm.property.PropertyTranslationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the design's "today" mechanism: every backend default date comes from
 * the injected Europe/Andorra Clock bean. 2026-12-01T23:30:00Z is 00:30 on
 * 2026-12-02 in Andorra, so a UTC- or system-zone-based implementation saves
 * 2026-12-01 (on a UTC server) and fails here.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OfferClockTest {

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-12-01T23:30:00Z"), ZoneId.of("Europe/Andorra"));
        }
    }

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private OfferRepository offerRepository;
    @Autowired private DealRepository dealRepository;
    @Autowired private ContactRepository contactRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private PropertyTranslationRepository propertyTranslationRepository;

    @Value("${app.default-agency-id}")
    private UUID defaultAgencyId;

    private OfferTestSupport http;

    private static final List<String> TEST_CONTACT_LAST_NAMES = List.of("Offer-ClockCreate", "Offer-ClockResubmit");
    private static final List<String> TEST_PROPERTY_CODES = List.of("OFFER-P-CLOCK");

    @BeforeEach
    @AfterEach
    void cleanUp() {
        OfferTestSupport.cleanUp(TEST_CONTACT_LAST_NAMES, TEST_PROPERTY_CODES, defaultAgencyId,
                contactRepository, dealRepository, offerRepository, propertyRepository, propertyTranslationRepository);
    }

    @BeforeEach
    void setUpHttp() {
        http = new OfferTestSupport(restTemplate);
    }

    private String dealWithProperty(Session session, String lastName) {
        String propertyId = propertyRepository.findByAgencyIdAndReferenceCode(defaultAgencyId, "OFFER-P-CLOCK")
                .map(p -> p.getId().toString())
                .orElseGet(() -> http.createProperty(session, "OFFER-P-CLOCK"));
        return http.createDeal(session, http.createContact(session, lastName), propertyId);
    }

    @Test
    void createWithoutSubmittedDateUsesTheAndorraDateNotUtc() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-ClockCreate");

        ResponseEntity<String> response = http.post(admin, "/api/deals/" + dealId + "/offer", """
            {"amount":320000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(offerRepository.findByDealId(UUID.fromString(dealId)).orElseThrow().getSubmittedDate())
                .isEqualTo(LocalDate.of(2026, 12, 2));
    }

    @Test
    void resubmissionWithoutSubmittedDateUsesTheAndorraDateNotUtc() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-ClockResubmit");
        String offerUrl = "/api/deals/" + dealId + "/offer";
        http.post(admin, offerUrl, """
            {"amount":320000,"submittedDate":"2026-11-01"}""");
        http.patch(admin, offerUrl, """
            {"status":"REJECTED","statusReason":"Offer-test seller refused"}""");

        ResponseEntity<String> response = http.patch(admin, offerUrl, """
            {"status":"SUBMITTED","amount":335000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(offerRepository.findByDealId(UUID.fromString(dealId)).orElseThrow().getSubmittedDate())
                .isEqualTo(LocalDate.of(2026, 12, 2));
    }
}
