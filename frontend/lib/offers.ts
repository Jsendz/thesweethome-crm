import { API_BASE_URL } from "./apiBaseUrl";
import { getCsrfToken } from "./auth";

// OfferStatus's declaration order (see backend/.../offer/OfferStatus.java).
export const OFFER_STATUSES = [
  "SUBMITTED",
  "COUNTERED",
  "ACCEPTED",
  "UNDER_CONDITIONS",
  "NOTARY_SCHEDULED",
  "COMPLETED",
  "REJECTED",
  "WITHDRAWN",
] as const;
export type OfferStatus = (typeof OFFER_STATUSES)[number];

// Mirror OfferStatus.isExit()/isAcceptedOrLater() on the backend: exits
// need a reason, and an offer that's ACCEPTED or later can't take one.
export const EXIT_STATUSES: OfferStatus[] = ["REJECTED", "WITHDRAWN"];
export const ACCEPTED_OR_LATER: OfferStatus[] = ["ACCEPTED", "UNDER_CONDITIONS", "NOTARY_SCHEDULED", "COMPLETED"];

// Mirrors the backend's OfferResponse (see backend/.../offer/OfferResponse.java)
// field for field. Dates are yyyy-MM-dd strings.
export type Offer = {
  id: string;
  dealId: string;
  amount: number;
  counterAmount: number | null;
  currency: string;
  status: OfferStatus;
  statusReason: string | null;
  submittedDate: string;
  notaryDate: string | null;
  conditions: string | null;
  notes: string | null;
  createdByUserId: string;
  createdByUserFullName: string;
  propertyAskingPrice: number | null;
  createdAt: string;
  updatedAt: string;
};

// Mirrors CreateOfferRequest. Status is always SUBMITTED and currency EUR
// on the backend, so neither is sent.
export type CreateOfferInput = {
  amount: number;
  submittedDate?: string;
  conditions?: string;
  notes?: string;
};

// Mirrors UpdateOfferRequest: every field optional, omitted = unchanged.
export type UpdateOfferInput = {
  amount?: number;
  counterAmount?: number;
  status?: OfferStatus;
  statusReason?: string;
  submittedDate?: string;
  notaryDate?: string;
  conditions?: string;
  notes?: string;
};

const euro = new Intl.NumberFormat("ca-AD", { style: "currency", currency: "EUR", maximumFractionDigits: 0 });

export function formatEuro(amount: number): string {
  return euro.format(amount);
}

function pad(n: number): string {
  return String(n).padStart(2, "0");
}

// yyyy-MM-dd for <input type="date">, from LOCAL date parts. Never
// toISOString().slice(0, 10): that's the UTC date, which in Andorra is
// still yesterday between midnight and 01:00/02:00 - the same bug Phase 4's
// activity form had with its default time.
export function todayForDateInput(): string {
  const now = new Date();
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

export async function fetchOffer(dealId: string): Promise<Offer | null> {
  const response = await fetch(`${API_BASE_URL}/api/deals/${dealId}/offer`, { credentials: "include" });
  if (response.status === 404) {
    return null;
  }
  if (!response.ok) {
    throw new Error(await errorMessage(response, "Could not load the offer."));
  }
  return response.json();
}

export async function createOffer(dealId: string, input: CreateOfferInput): Promise<Offer> {
  return send(dealId, "POST", input);
}

export async function updateOffer(dealId: string, input: UpdateOfferInput): Promise<Offer> {
  return send(dealId, "PATCH", input);
}

async function send(dealId: string, method: "POST" | "PATCH", body: unknown): Promise<Offer> {
  const response = await fetch(`${API_BASE_URL}/api/deals/${dealId}/offer`, {
    method,
    credentials: "include",
    headers: {
      "Content-Type": "application/json",
      "X-XSRF-TOKEN": getCsrfToken() ?? "",
    },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    throw new Error(await errorMessage(response, "Could not save the offer."));
  }
  return response.json();
}

// Spring's error body for a ResponseStatusException carries our reason in
// "message" (server.error.include-message: always) - surface it verbatim,
// same pattern as uploadMedia in lib/properties.ts.
async function errorMessage(response: Response, fallback: string): Promise<string> {
  try {
    const body = await response.json();
    if (typeof body?.message === "string" && body.message) {
      return body.message;
    }
  } catch {
    // Not JSON - keep the fallback.
  }
  return fallback;
}
