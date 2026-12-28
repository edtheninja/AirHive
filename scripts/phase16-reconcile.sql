CREATE TABLE rehearsal.dispositions AS
SELECT c.*, b.pnr, b.seat FROM rehearsal.candidates c
LEFT JOIN bookings b ON b.id = c.booking_id WITH NO DATA;
CREATE UNIQUE INDEX disposition_source ON rehearsal.dispositions
    (booking_id, leg_id) NULLS NOT DISTINCT;

DO $$
DECLARE
    pass integer;
    added integer;
BEGIN
    FOR pass IN 1..2 LOOP
        INSERT INTO rehearsal.dispositions
        SELECT c.*, b.pnr, b.seat FROM rehearsal.candidates c
        LEFT JOIN bookings b ON b.id = c.booking_id
        ON CONFLICT DO NOTHING;
        GET DIAGNOSTICS added = ROW_COUNT;
        IF pass = 2 AND added <> 0 THEN
            RAISE EXCEPTION 'Repeat backfill inserted % extra rows', added;
        END IF;
        IF EXISTS (
            SELECT 1 FROM bookings b FULL JOIN
                (SELECT * FROM rehearsal.dispositions WHERE booking_id IS NOT NULL) d
                ON b.id = d.booking_id
            WHERE b.id IS NULL OR d.booking_id IS NULL OR
                (b.pnr,b.flight_id,b.user_id,b.travel_date,b.status,b.seat) IS DISTINCT FROM
                (d.pnr,d.leg_id,d.user_id,d.travel_date,d.status,d.seat)
        ) OR EXISTS (
            SELECT 1 FROM flight f LEFT JOIN rehearsal.dispositions d ON f.id = d.leg_id
            WHERE d.leg_id IS NULL OR f.scheduled_departure::date IS DISTINCT FROM d.candidate_date
        ) OR EXISTS (
            SELECT 1 FROM rehearsal.dispositions WHERE cardinality(review_reasons) = 0
        ) THEN
            RAISE EXCEPTION 'Source reconciliation failed on pass %', pass;
        END IF;
    END LOOP;
END $$;
SELECT status, user_id IS NOT NULL AS owned, leg_id IS NOT NULL AS linked, count(*)
FROM rehearsal.dispositions GROUP BY 1,2,3 ORDER BY 1,2,3;
