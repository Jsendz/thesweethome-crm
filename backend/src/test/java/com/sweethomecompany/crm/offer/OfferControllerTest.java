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
            "Offer-BadAmount", "Offer-Cold", "Offer-Get", "Offer-Agent",
            "Offer-AmountOnly", "Offer-CounterNo", "Offer-CounterOk", "Offer-Accepted", "Offer-UnderCond",
            "Offer-NotaryNo", "Offer-NotaryOk", "Offer-NotaryExisting", "Offer-Completed", "Offer-RejectNo",
            "Offer-WithdrawNo", "Offer-RejectOk", "Offer-WithdrawOk", "Offer-ExitFromAccepted",
            "Offer-ExitFromCompleted", "Offer-ResubmitRejected", "Offer-ResubmitWithdrawn", "Offer-ResubmitDate",
            "Offer-ReReject", "Offer-AuditUpdate", "Offer-PatchMissing", "Offer-ResubmitCounter",
            "Offer-ResubmitCounterNo", "Offer-DealSummary", "Offer-DealNoOffer");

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

    // ---------------------------------------------------------------- update

    /** A deal with a property and a freshly created 320000 SUBMITTED offer. */
    private String dealWithOffer(Session session, String lastName) {
        String dealId = dealWithProperty(session, lastName);
        ResponseEntity<String> created = http.post(session, offerUrl(dealId), """
            {"amount":320000}""");
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return dealId;
    }

    private ResponseEntity<String> patchOffer(Session session, String dealId, String json) {
        return http.patch(session, offerUrl(dealId), json);
    }

    private void patchOk(Session session, String dealId, String json) {
        assertThat(patchOffer(session, dealId, json).getStatusCode()).as(json).isEqualTo(HttpStatus.OK);
    }

    @Test
    void updatingOnlyTheAmountSavesItWithoutTouchingTheDealStage() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-AmountOnly");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"amount":330000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(offerFor(dealId).getAmount()).isEqualByComparingTo(new BigDecimal("330000"));
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.OFFER_MADE);
        assertThat(offerTriggeredDealRows(dealId)).hasSize(1);
    }

    @Test
    void counteredWithoutACounterAmountReturns400() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-CounterNo");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"status":"COUNTERED"}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.SUBMITTED);
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.OFFER_MADE);
    }

    @Test
    void counteredWithACounterAmountSavesItAndMovesTheDealToNegotiation() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-CounterOk");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"status":"COUNTERED","counterAmount":340000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.COUNTERED);
        assertThat(offer.getCounterAmount()).isEqualByComparingTo(new BigDecimal("340000"));
        assertThat(offer.getAmount()).isEqualByComparingTo(new BigDecimal("320000"));
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.NEGOTIATION);
    }

    @Test
    void acceptedMovesTheDealToUnderContract() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-Accepted");

        patchOk(admin, dealId, """
            {"status":"ACCEPTED"}""");

        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.UNDER_CONTRACT);
    }

    @Test
    void underConditionsMovesTheDealToUnderContract() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-UnderCond");

        patchOk(admin, dealId, """
            {"status":"UNDER_CONDITIONS","conditions":"Subject to mortgage approval"}""");

        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.UNDER_CONTRACT);
        assertThat(offerFor(dealId).getConditions()).isEqualTo("Subject to mortgage approval");
    }

    @Test
    void notaryScheduledWithoutANotaryDateReturns400() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-NotaryNo");
        patchOk(admin, dealId, """
            {"status":"ACCEPTED"}""");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"status":"NOTARY_SCHEDULED"}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.ACCEPTED);
    }

    @Test
    void notaryScheduledWithANotaryDateSucceedsAndKeepsUnderContract() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-NotaryOk");
        patchOk(admin, dealId, """
            {"status":"ACCEPTED"}""");
        int dealRowsBefore = offerTriggeredDealRows(dealId).size();

        patchOk(admin, dealId, """
            {"status":"NOTARY_SCHEDULED","notaryDate":"2027-01-15"}""");

        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.NOTARY_SCHEDULED);
        assertThat(offer.getNotaryDate()).isEqualTo(LocalDate.of(2027, 1, 15));
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.UNDER_CONTRACT);
        // ACCEPTED and NOTARY_SCHEDULED map to the same stage: no second automatic move.
        assertThat(offerTriggeredDealRows(dealId)).hasSize(dealRowsBefore);
    }

    @Test
    void notaryScheduledSucceedsWhenTheOfferAlreadyHasANotaryDate() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-NotaryExisting");
        patchOk(admin, dealId, """
            {"notaryDate":"2027-02-01"}""");

        patchOk(admin, dealId, """
            {"status":"NOTARY_SCHEDULED"}""");

        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.NOTARY_SCHEDULED);
        assertThat(offerFor(dealId).getNotaryDate()).isEqualTo(LocalDate.of(2027, 2, 1));
    }

    @Test
    void completedMovesTheDealToClosedWon() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-Completed");

        patchOk(admin, dealId, """
            {"status":"COMPLETED"}""");

        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.CLOSED_WON);
    }

    @Test
    void rejectedWithoutAReasonReturns400() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-RejectNo");

        for (String body : List.of("{\"status\":\"REJECTED\"}", "{\"status\":\"REJECTED\",\"statusReason\":\"   \"}")) {
            assertThat(patchOffer(admin, dealId, body).getStatusCode()).as(body).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.SUBMITTED);
    }

    @Test
    void withdrawnWithoutAReasonReturns400() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-WithdrawNo");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"status":"WITHDRAWN"}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.SUBMITTED);
    }

    @Test
    void rejectedWithAReasonSavesItAndLeavesTheDealStageUnchanged() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-RejectOk");
        patchOk(admin, dealId, """
            {"status":"COUNTERED","counterAmount":340000}""");

        patchOk(admin, dealId, """
            {"status":"REJECTED","statusReason":"Offer-test financing fell through"}""");

        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.REJECTED);
        assertThat(offer.getStatusReason()).isEqualTo("Offer-test financing fell through");
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.NEGOTIATION);
    }

    @Test
    void withdrawnWithAReasonSavesItAndLeavesTheDealStageUnchanged() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-WithdrawOk");

        patchOk(admin, dealId, """
            {"status":"WITHDRAWN","statusReason":"Offer-test buyer backed out"}""");

        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.WITHDRAWN);
        assertThat(offer.getStatusReason()).isEqualTo("Offer-test buyer backed out");
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.OFFER_MADE);
    }

    @Test
    void rejectedOrWithdrawnFromAcceptedReturns409() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ExitFromAccepted");
        patchOk(admin, dealId, """
            {"status":"ACCEPTED"}""");

        for (String exit : List.of("REJECTED", "WITHDRAWN")) {
            ResponseEntity<String> response = patchOffer(admin, dealId, """
                {"status":"%s","statusReason":"Offer-test too late"}""".formatted(exit));
            assertThat(response.getStatusCode()).as(exit).isEqualTo(HttpStatus.CONFLICT);
            assertThat(response.getBody()).contains("An accepted offer can't be rejected or withdrawn");
        }
        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.ACCEPTED);
        assertThat(offerFor(dealId).getStatusReason()).isNull();
    }

    @Test
    void rejectedFromCompletedReturns409() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ExitFromCompleted");
        patchOk(admin, dealId, """
            {"status":"COMPLETED"}""");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"status":"REJECTED","statusReason":"Offer-test too late"}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.COMPLETED);
    }

    @Test
    void resubmittingARejectedOfferClearsReasonAndCounterAndMovesTheDealToOfferMade() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ResubmitRejected");
        patchOk(admin, dealId, """
            {"status":"COUNTERED","counterAmount":340000,"submittedDate":"2026-11-01"}""");
        patchOk(admin, dealId, """
            {"status":"REJECTED","statusReason":"Offer-test seller refused"}""");

        patchOk(admin, dealId, """
            {"status":"SUBMITTED","amount":335000}""");

        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.SUBMITTED);
        assertThat(offer.getStatusReason()).isNull();
        assertThat(offer.getCounterAmount()).isNull();
        assertThat(offer.getAmount()).isEqualByComparingTo(new BigDecimal("335000"));
        assertThat(offer.getSubmittedDate()).isEqualTo(LocalDate.now(ZoneId.of("Europe/Andorra")));
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.OFFER_MADE);
    }

    @Test
    void resubmittingAWithdrawnOfferBehavesTheSame() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ResubmitWithdrawn");
        patchOk(admin, dealId, """
            {"status":"COUNTERED","counterAmount":340000,"submittedDate":"2026-11-01"}""");
        patchOk(admin, dealId, """
            {"status":"WITHDRAWN","statusReason":"Offer-test buyer paused"}""");

        patchOk(admin, dealId, """
            {"status":"SUBMITTED","amount":336000}""");

        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.SUBMITTED);
        assertThat(offer.getStatusReason()).isNull();
        assertThat(offer.getCounterAmount()).isNull();
        assertThat(offer.getAmount()).isEqualByComparingTo(new BigDecimal("336000"));
        assertThat(offer.getSubmittedDate()).isEqualTo(LocalDate.now(ZoneId.of("Europe/Andorra")));
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.OFFER_MADE);
    }

    @Test
    void resubmittingWithAnExplicitSubmittedDateUsesIt() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ResubmitDate");
        patchOk(admin, dealId, """
            {"status":"REJECTED","statusReason":"Offer-test seller refused"}""");

        patchOk(admin, dealId, """
            {"status":"SUBMITTED","amount":335000,"submittedDate":"2026-11-28"}""");

        assertThat(offerFor(dealId).getSubmittedDate()).isEqualTo(LocalDate.of(2026, 11, 28));
    }

    // Ledger ruling (Task 2): resubmission clears the old counter *before*
    // applying the request, so a fresh counter sent with it is kept.
    @Test
    void resubmittingStraightToCounteredKeepsTheCounterSentInTheSameRequest() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ResubmitCounter");
        patchOk(admin, dealId, """
            {"status":"COUNTERED","counterAmount":340000}""");
        patchOk(admin, dealId, """
            {"status":"REJECTED","statusReason":"Offer-test seller refused"}""");

        patchOk(admin, dealId, """
            {"status":"COUNTERED","counterAmount":345000}""");

        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.COUNTERED);
        assertThat(offer.getCounterAmount()).isEqualByComparingTo(new BigDecimal("345000"));
        assertThat(offer.getStatusReason()).isNull();
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.NEGOTIATION);
    }

    @Test
    void resubmittingStraightToCounteredWithoutAFreshCounterReturns400() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ResubmitCounterNo");
        patchOk(admin, dealId, """
            {"status":"COUNTERED","counterAmount":340000}""");
        patchOk(admin, dealId, """
            {"status":"REJECTED","statusReason":"Offer-test seller refused"}""");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"status":"COUNTERED"}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(offerFor(dealId).getStatus()).isEqualTo(OfferStatus.REJECTED);
    }

    @Test
    void resendingRejectedWithANewReasonUpdatesTheReasonOnly() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-ReReject");
        patchOk(admin, dealId, """
            {"status":"COUNTERED","counterAmount":340000,"submittedDate":"2026-11-01"}""");
        patchOk(admin, dealId, """
            {"status":"REJECTED","statusReason":"first"}""");
        int dealRowsBefore = offerTriggeredDealRows(dealId).size();

        patchOk(admin, dealId, """
            {"status":"REJECTED","statusReason":"second"}""");

        Offer offer = offerFor(dealId);
        assertThat(offer.getStatus()).isEqualTo(OfferStatus.REJECTED);
        assertThat(offer.getStatusReason()).isEqualTo("second");
        // Not a resubmission: the counter and submitted date are untouched.
        assertThat(offer.getCounterAmount()).isEqualByComparingTo(new BigDecimal("340000"));
        assertThat(offer.getSubmittedDate()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(deal(dealId).getStage()).isEqualTo(DealStage.NEGOTIATION);
        assertThat(offerTriggeredDealRows(dealId)).hasSize(dealRowsBefore);
    }

    @Test
    void anUpdateWritesAnOfferUpdateAuditRowWithTheChangedFields() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-AuditUpdate");
        UUID offerId = offerFor(dealId).getId();

        patchOk(admin, dealId, """
            {"amount":330000}""");

        List<AuditLog> rows = auditLogRepository.findAll().stream()
                .filter(row -> row.getAction() == AuditAction.UPDATE
                        && "OFFER".equals(row.getEntityType())
                        && row.getEntityId().equals(offerId))
                .toList();
        assertThat(rows).hasSize(1);
        JsonNode amountChange = detail(rows.get(0)).path("amount");
        assertThat(amountChange.path("from").decimalValue()).isEqualByComparingTo(new BigDecimal("320000"));
        assertThat(amountChange.path("to").decimalValue()).isEqualByComparingTo(new BigDecimal("330000"));
    }

    // ----------------------------------------------------- deal offer summary

    private JsonNode json(ResponseEntity<String> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        try {
            return objectMapper.readTree(response.getBody());
        } catch (Exception e) {
            throw new AssertionError("Unparseable body: " + response.getBody(), e);
        }
    }

    private JsonNode listEntry(Session session, String dealId) {
        for (JsonNode node : json(http.get(session, "/api/deals"))) {
            if (dealId.equals(node.path("id").asText())) {
                return node;
            }
        }
        throw new AssertionError("Deal " + dealId + " missing from GET /api/deals");
    }

    @Test
    void dealDetailAndListIncludeTheOfferSummary() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithOffer(admin, "Offer-DealSummary");

        for (JsonNode node : List.of(json(http.get(admin, "/api/deals/" + dealId)), listEntry(admin, dealId))) {
            assertThat(node.path("offerStatus").asText()).isEqualTo("SUBMITTED");
            assertThat(node.path("offerAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("320000"));
        }
    }

    @Test
    void aDealWithoutAnOfferHasNullOfferFields() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-DealNoOffer");

        for (JsonNode node : List.of(json(http.get(admin, "/api/deals/" + dealId)), listEntry(admin, dealId))) {
            assertThat(node.has("offerStatus")).isTrue();
            assertThat(node.get("offerStatus").isNull()).isTrue();
            assertThat(node.has("offerAmount")).isTrue();
            assertThat(node.get("offerAmount").isNull()).isTrue();
        }
    }

    @Test
    void updatingANonexistentOfferReturns404() {
        Session admin = http.loginAsAdmin();
        String dealId = dealWithProperty(admin, "Offer-PatchMissing");

        ResponseEntity<String> response = patchOffer(admin, dealId, """
            {"amount":330000}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
