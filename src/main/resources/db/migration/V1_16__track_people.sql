-- Who a track credits as performers, lyrics authors and arrangers, in order per kind: a spexare in Spexregister, by
-- id, or the name of someone outside FGV as written; one of the two. A spexare's name is never stored: it is asked of
-- Spexregister (role MEDIA) when shown, so that everyone is credited by the one name Spexregister has for them. The
-- free-text columns go; Spexify is not live, so their values are not carried over.
CREATE TABLE track_person
(
    track_id   BIGINT       NOT NULL,
    position   INT          NOT NULL,
    kind       VARCHAR(20)  NOT NULL,
    spexare_id CHAR(36)     NULL,
    name       VARCHAR(255) NULL,
    PRIMARY KEY (track_id, position),
    CONSTRAINT fk_track_person_track FOREIGN KEY (track_id) REFERENCES track (id) ON DELETE CASCADE,
    INDEX idx_track_person_spexare (spexare_id),
    INDEX idx_track_person_name (name)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

ALTER TABLE track
    DROP COLUMN performers,
    DROP COLUMN lyrics_author,
    DROP COLUMN arranger;
