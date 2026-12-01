ALTER TABLE members
    ADD COLUMN member_id UUID NOT NULL DEFAULT gen_random_uuid() UNIQUE;
