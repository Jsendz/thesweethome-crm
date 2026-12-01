package com.sweethomecompany.crm.offer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sweethomecompany.crm.audit.AuditAction;
import com.sweethomecompany.crm.audit.AuditLog;
import com.sweethomecompany.crm.audit.AuditLogRepository;
import com.sweethomecompany.crm.contact.ContactRepository;
import com.sweethomecompany.crm.deal.Deal;
import com.sweethomecompany.crm.deal.DealRepository;
import com.sweethomecompany.crm.deal.DealStage;
import com.sweethomecompany.crm.offer.OfferTestSupport.Session;
import com.sweethomecompany.crm.property.PropertyRepository;
import com.sweethomecompany.crm.property.PropertyTranslationRepository;
import com.sweethomecompany.crm.user.AppUser;
import com.sweethomecompany.crm.user.AppUserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OfferControllerTest {

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private OfferRepository offerRepository;
    @Autowired private OfferController offerController;
    @Autowired private DealRepository dealRepository;
    @Autowired private ContactRepository contactRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private PropertyTranslationRepository propertyTranslationRepository;
    @Autowired private AppUserRepository appUserRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private ObjectMapper objectMapper;

    @Value("${app.default-agency-id}")
    private UUID defaultAgencyId;

    private OfferTestSupport http;

    private static final List<String> TEST_CONTACT_LAST_NAMES = List.of(
            "Offer-Create", "Offer-ExplicitDate", "Offer-Second", "Offer-Race", "Offer-NoProperty",
            "Offer-BadAmount", "Offer-Cold", "Offer-Get", "Offer-Agent");

    private static final List<String> TEST_PROPERTY_CODES = List.of("OFFER-P-1");

    private static final String AGENT_EMAIL = "offer-agent@example.com";
    private static final String AGENT_PASSWORD = "a-strong-password";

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

    /** A deal for a fresh contact, linked to OFFER-P-1 (created on first use). */
    private String dealWithProperty(Session session, String lastName) {
        String propertyId = propertyRepository.findByAgencyIdAndReferenceCode(defaultAgencyId, "OFFER-P-1")
                .map(p -> p.getId().toString())
                .orElseGet(() -> http.createProperty(session, "OFFER-P-1"));
        return http.createDeal(session, http.createContact(session, lastName), propertyId);
    }

    private String offerUrl(String dealId) {
        return "/api/deals/" + dealId + "/offer";
    }

    private Deal deal(String dealId) {
        return dealRepository.findById(UUID.fromString(dealId)).orElseThrow();
    }

    private Offer offerFor(String dealId) {
        return offerRepository.findByDealId(UUID.fromString(dealId)).orElseThrow();
    }

    private List<AuditLog> offerTriggeredDealRows(String dealId) {
        return auditLogRepository.findAll().stream()
                .filter(row -> row.getAction() == AuditAction.UPDATE
                        && "DEAL".equals(row.getEntityType())
                        && row.getEntityId().equals(UUID.fromString(dealId))
                        && "OFFER".equals(detail(row).path("triggeredBy").asText()))
                .toList();
    }

    /** audit_log.detail is jsonb: Postgres re-serialises it (spaces, key order), so parse, don't string-match. */
    private JsonNode detail(AuditLog row) {
        if (row.getDetail() == null) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(row.getDetail());
        } catch (Exception e) {
            throw new AssertionError("Unparseable audit detail: " + row.getDetail(), e);
        }
    }

    @Test
    void creatingAnOfferDefaultsToSubmittedAndTodayAndMovesTheDealToOfferMade() {
        Session admin = http.loginAsAdmin();
        AppUser adminUser = appUserRepository.findByEmail("admin@example.com").orElseThrow();
        String dealId = dealWithProperty(admin, "Offer-Create");

        ResponseEntity<String> response = http.post(admin, offerUrl(dealId), """
            {"amount":320000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).contains("\"status\":\"SUBMITTED\"");
        assertThat(response.getBody()).contains("\"currency\":\"EUR\"");
        assertThat(response.getBody()).contains("\"propertyAskingPrice\":350000");
        Offer saved = offerFor(dealId);
        assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("320000"));
        assertThat(saved.getSubmittedDate()).isEqualTo(LocalDate.now(ZoneId.of("Europe/Andorra")));
        assertThat(saved.getCreatedByUserId()).isEqualTo(adminUser.getId());
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.OFFER_MADE);
        assertThat(auditLogRepository.findAll().stream()
                .anyMatch(row -> row.getAction() == AuditAction.CREATE
                        && "OFFER".equals(row.getEntityType())
                        && row.getEntityId().equals(saved.getId()))).isTrue();
        List<AuditLog> dealRows = offerTriggeredDealRows(dealId);
        assertThat(dealRows).hasSize(1);
        assertThat(detail(dealRows.get(0)).path("stage").path("from").asText()).isEqualTo("LEAD");
        assertThat(detail(dealRows.get(0)).path("stage").path("to").asText()).isEqualTo("OFFER_MADE");
    }

    @Test
    void creatingAnOfferWithAnExplicitSubmittedDateUsesIt() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-ExplicitDate");

        ResponseEntity<String> response = http.post(admin, offerUrl(dealId), """
            {"amount":320000,"submittedDate":"2026-11-20"}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(offerFor(dealId).getSubmittedDate()).isEqualTo(LocalDate.of(2026, 11, 20));
    }

    @Test
    void creatingASecondOfferOnTheSameDealReturns409() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-Second");
        http.post(admin, offerUrl(dealId), """
            {"amount":320000}""");

        ResponseEntity<String> response = http.post(admin, offerUrl(dealId), """
            {"amount":330000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(offerFor(dealId).getAmount()).isEqualByComparingTo(new BigDecimal("320000"));
    }

    @Test
    void creatingASecondOfferWhenTheUniqueConstraintFiresReturns409() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-Race");
        http.post(admin, offerUrl(dealId), """
            {"amount":320000}""");
        AppUser adminUser = appUserRepository.findByEmail("admin@example.com").orElseThrow();

        Offer second = new Offer();
        second.setId(UUID.randomUUID());
        second.setAgencyId(defaultAgencyId);
        second.setDealId(UUID.fromString(dealId));
        second.setAmount(new BigDecimal("330000"));
        second.setCurrency("EUR");
        second.setStatus(OfferStatus.SUBMITTED);
        second.setSubmittedDate(LocalDate.of(2026, 12, 1));
        second.setCreatedByUserId(adminUser.getId());
        second.setCreatedAt(Instant.now());
        second.setUpdatedAt(Instant.now());

        assertThatThrownBy(() -> offerController.insertOrConflict(second))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void creatingAnOfferOnADealWithNoPropertyReturns400() {
        Session admin = http.loginAsAdmin();
        String dealId = http.createDeal(admin, http.createContact(admin, "Offer-NoProperty"), null);

        ResponseEntity<String> response = http.post(admin, offerUrl(dealId), """
            {"amount":320000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("Link a property to this deal before logging an offer.");
        assertThat(offerRepository.findByDealId(UUID.fromString(dealId))).isEmpty();
    }

    @Test
    void creatingAnOfferOnANonexistentDealReturns404() {
        Session admin = http.loginAsAdmin();

        ResponseEntity<String> response = http.post(admin, offerUrl(UUID.randomUUID().toString()), """
            {"amount":320000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void creatingAnOfferWithMissingOrNonPositiveAmountReturns400() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-BadAmount");

        for (String body : List.of("{}", "{\"amount\":0}", "{\"amount\":-5}")) {
            ResponseEntity<String> response = http.post(admin, offerUrl(dealId), body);
            assertThat(response.getStatusCode()).as(body).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(offerRepository.findByDealId(UUID.fromString(dealId))).isEmpty();
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.LEAD);
    }

    @Test
    void creatingAnOfferOnAColdDealReactivatesItAndKeepsTheColdReason() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-Cold");
        http.patch(admin, "/api/deals/" + dealId, """
            {"stage":"COLD","coldReason":"Offer-test cold"}""");
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.COLD);

        ResponseEntity<String> response = http.post(admin, offerUrl(dealId), """
            {"amount":320000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Deal reactivated = deal(dealId);
        assertThat(reactivated.getStage()).isEqualTo(DealStage.OFFER_MADE);
        assertThat(reactivated.getColdReason()).isEqualTo("Offer-test cold");
        assertThat(reactivated.getColdMarkedAt()).isNotNull();
    }

    @Test
    void getReturnsTheOfferAnd404WhenThereIsNone() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-Get");

        assertThat(http.get(admin, offerUrl(dealId)).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        http.post(admin, offerUrl(dealId), """
            {"amount":320000,"conditions":"Subject to mortgage approval"}""");
        ResponseEntity<String> response = http.get(admin, offerUrl(dealId));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"dealId\":\"" + dealId + "\"");
        assertThat(response.getBody()).contains("\"conditions\":\"Subject to mortgage approval\"");
        assertThat(response.getBody()).contains("\"createdByUserFullName\"");
    }

    @Test
    void aNonAdminAgentCanCreateAnOffer() {
        Session admin = http.loginAsAdmin();
        // 201 the first time, 409 on later runs once the user exists - either is fine.
        http.post(admin, "/api/users", """
            {"email":"%s","password":"%s","fullName":"Offer Agent","role":"AGENT"}"""
            .formatted(AGENT_EMAIL, AGENT_PASSWORD));
        String dealId = dealWithProperty(admin, "Offer-Agent");
        Session agent = http.loginAs(AGENT_EMAIL, AGENT_PASSWORD);

        ResponseEntity<String> response = http.post(agent, offerUrl(dealId), """
            {"amount":320000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.OFFER_MADE);
    }
}
