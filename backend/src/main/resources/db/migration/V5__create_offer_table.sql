CREATE TABLE offer (
    id uuid PRIMARY KEY,
    agency_id uuid NOT NULL REFERENCES agency(id),
    deal_id uuid NOT NULL UNIQUE REFERENCES deal(id),
    amount numeric(14,2) NOT NULL CHECK (amount > 0),
    counter_amount numeric(14,2) CHECK (counter_amount > 0),
    currency text NOT NULL DEFAULT 'EUR',
    status text NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN
        ('SUBMITTED','COUNTERED','ACCEPTED','UNDER_CONDITIONS',
         'NOTARY_SCHEDULED','COMPLETED','REJECTED','WITHDRAWN')),
    status_reason text,
    submitted_date date NOT NULL DEFAULT current_date,
    notary_date date,
    conditions text,
    notes text,
    created_by_user_id uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX offer_agency_id_idx ON offer (agency_id);
