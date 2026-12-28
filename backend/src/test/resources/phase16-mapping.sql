-- Run against a sanitized V4 snapshot only. Keep row-level results restricted.
-- A candidate date is the stored wall date pending source zone verification.
WITH candidates AS (
    SELECT f.id AS leg_id, f.scheduled_departure::date AS candidate_date,
           b.id AS booking_id, b.user_id, b.travel_date, b.status,
           array_remove(ARRAY[
               CASE WHEN f.id IS NOT NULL THEN 'verify_time_basis' END,
               CASE WHEN b.id IS NOT NULL AND b.user_id IS NULL THEN 'unknown_owner' END,
               CASE WHEN f.id IS NULL THEN 'missing_link' END,
               CASE WHEN b.travel_date <> f.scheduled_departure::date THEN 'date_mismatch' END,
               CASE WHEN b.flight <> f.flight_number THEN 'number_mismatch' END,
               CASE WHEN b.id IS NOT NULL THEN 'verify_seat_label' END,
               CASE WHEN f.id IS NOT NULL AND count(b.id) OVER
                   (PARTITION BY f.id, upper(trim(b.seat))) > 1 THEN 'duplicate_seat' END
           ], NULL) AS review_reasons
    FROM flight f FULL JOIN bookings b ON b.flight_id = f.id
)
SELECT * FROM candidates ORDER BY leg_id, booking_id;
