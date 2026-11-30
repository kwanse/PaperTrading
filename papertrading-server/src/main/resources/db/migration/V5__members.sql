CREATE TABLE members (
    login_id VARCHAR(20) PRIMARY KEY CHECK (login_id = lower(login_id)),
    password_hash TEXT NOT NULL,
    nickname VARCHAR(20) NOT NULL
);
