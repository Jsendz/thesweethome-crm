package com.sweethomecompany.crm.offer;

import com.sweethomecompany.crm.contact.ContactRepository;
import com.sweethomecompany.crm.deal.DealRepository;
import com.sweethomecompany.crm.property.PropertyRepository;
import com.sweethomecompany.crm.property.PropertyTranslationRepository;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.util.List;
import java.util.UUID;

/**
 * Shared HTTP helpers and marker-scoped cleanup for the offer test classes.
 * Same helpers as DealControllerTest, plus createDeal/patch. Cleanup only
 * deletes rows carrying the caller's synthetic markers - never deleteAll().
 */
final class OfferTestSupport {

    record Session(String csrfToken, String sessionCookie) {}

    private final TestRestTemplate restTemplate;

    OfferTestSupport(TestRestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    static void cleanUp(List<String> contactLastNames, List<String> propertyCodes, UUID agencyId,
                        ContactRepository contactRepository, DealRepository dealRepository,
                        OfferRepository offerRepository, PropertyRepository propertyRepository,
                        PropertyTranslationRepository propertyTranslationRepository) {
        contactRepository.findAll().stream()
                .filter(c -> contactLastNames.contains(c.getLastName()))
                .forEach(contact -> {
                    dealRepository.findByContactId(contact.getId()).forEach(deal -> {
                        offerRepository.findByDealId(deal.getId()).ifPresent(offerRepository::delete);
                        dealRepository.delete(deal);
                    });
                    contactRepository.delete(contact);
                });
        propertyCodes.forEach(code ->
                propertyRepository.findByAgencyIdAndReferenceCode(agencyId, code).ifPresent(property -> {
                    propertyTranslationRepository.deleteAll(
                            propertyTranslationRepository.findByPropertyId(property.getId()));
                    propertyRepository.delete(property);
                }));
    }

    private static String extractCookie(ResponseEntity<?> response, String name) {
        for (String cookie : response.getHeaders().get(HttpHeaders.SET_COOKIE)) {
            if (cookie.startsWith(name + "=")) {
                return cookie.split(";")[0].substring(name.length() + 1);
            }
        }
        throw new AssertionError(name + " cookie not found");
    }

    Session loginAs(String email, String password) {
        ResponseEntity<String> csrfResponse = restTemplate.getForEntity("/api/auth/me", String.class);
        String csrfToken = extractCookie(csrfResponse, "XSRF-TOKEN");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.add("X-XSRF-TOKEN", csrfToken);
        headers.add(HttpHeaders.COOKIE, "XSRF-TOKEN=" + csrfToken);
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("email", email);
        body.add("password", password);
        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/auth/login", new HttpEntity<>(body, headers), String.class);
        return new Session(csrfToken, extractCookie(response, "SESSION"));
    }

    Session loginAsAdmin() {
        return loginAs("admin@example.com", "change-me-now");
    }

    HttpHeaders authedHeaders(Session session) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.add("X-XSRF-TOKEN", session.csrfToken());
        headers.add(HttpHeaders.COOKIE, "XSRF-TOKEN=" + session.csrfToken() + "; SESSION=" + session.sessionCookie());
        return headers;
    }

    ResponseEntity<String> post(Session session, String url, String json) {
        return restTemplate.postForEntity(url, new HttpEntity<>(json, authedHeaders(session)), String.class);
    }

    ResponseEntity<String> patch(Session session, String url, String json) {
        return restTemplate.exchange(url, HttpMethod.PATCH, new HttpEntity<>(json, authedHeaders(session)), String.class);
    }

    ResponseEntity<String> get(Session session, String url) {
        return restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(authedHeaders(session)), String.class);
    }

    String createContact(Session session, String lastName) {
        String json = """
            {"contactType":"BUYER","firstName":"Test","lastName":"%s","source":"MANUAL"}""".formatted(lastName);
        return extractId(post(session, "/api/contacts", json).getBody());
    }

    String createProperty(Session session, String referenceCode) {
        String json = """
            {"referenceCode":"%s","propertyType":"APARTMENT","operation":"SALE",
             "price":350000,"caTitle":"Test property"}""".formatted(referenceCode);
        return extractId(post(session, "/api/properties", json).getBody());
    }

    String createDeal(Session session, String contactId, String propertyIdOrNull) {
        String json = propertyIdOrNull == null
            ? """
                {"contactId":"%s"}""".formatted(contactId)
            : """
                {"contactId":"%s","propertyId":"%s"}""".formatted(contactId, propertyIdOrNull);
        return extractId(post(session, "/api/deals", json).getBody());
    }

    static String extractId(String json) {
        int start = json.indexOf("\"id\":\"") + 6;
        int end = json.indexOf("\"", start);
        return json.substring(start, end);
    }
}
