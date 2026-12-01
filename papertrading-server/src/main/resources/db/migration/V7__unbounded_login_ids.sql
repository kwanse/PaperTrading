ALTER TABLE members
    DROP CONSTRAINT members_pkey,
    DROP CONSTRAINT members_member_id_key,
    ALTER COLUMN login_id TYPE TEXT;

-- 긴 아이디도 원문 전체를 비교하여 중복을 판정한다.
ALTER TABLE members
    ADD PRIMARY KEY (member_id),
    ADD CONSTRAINT members_login_id_unique EXCLUDE USING hash (login_id WITH =);
