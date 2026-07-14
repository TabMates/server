-- Account deletion anonymizes a user's group_participants row instead of removing it, so tab
-- entries and splits that reference it keep working and other members' balances stay intact. The
-- anonymized row is marked with the new DELETED user type. Hibernate generated the original check
-- constraint with only the three pre-existing enum values, so writing DELETED is rejected until
-- the constraint is widened. Production runs ddl-auto=validate and never regenerates it.
ALTER TABLE group_service.group_participants
    DROP CONSTRAINT IF EXISTS group_participants_user_type_check;

ALTER TABLE group_service.group_participants
    ADD CONSTRAINT group_participants_user_type_check
        CHECK (user_type IN ('REGISTERED', 'ANONYMOUS', 'PLACEHOLDER', 'DELETED'));
