-- Run only on an approved isolated Task database after V1 through V5, as its runtime role.
-- psql stops on the first unexpected result. A disconnected session also rolls back.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path = pg_catalog;
SET LOCAL statement_timeout = '5s';
SET LOCAL lock_timeout = '2s';
SELECT set_config('jarvis.acceptance.expected_database', :'expected_database', true);

DO $test$
DECLARE
    actor uuid := gen_random_uuid();
    profile uuid := gen_random_uuid();
    evidence uuid := gen_random_uuid();
    task_id_fixture uuid := gen_random_uuid();
    missing_task uuid := gen_random_uuid();
    fixture_day date := DATE '2026-12-04';
    relation text;
BEGIN
    IF current_database() <> current_setting('jarvis.acceptance.expected_database') THEN
        RAISE EXCEPTION 'Connected database differs from the approved fixture';
    END IF;
    FOREACH relation IN ARRAY ARRAY['task_automation.profile_preparation', 'task_automation.profile_completion'] LOOP
        IF NOT has_table_privilege(current_user, relation, 'SELECT')
           OR NOT has_table_privilege(current_user, relation, 'INSERT')
           OR has_table_privilege(current_user, relation, 'UPDATE, DELETE, TRUNCATE') THEN
            RAISE EXCEPTION 'Unexpected profile runtime privileges';
        END IF;
    END LOOP;

    INSERT INTO task_automation.task(owner_id, task_id, current_revision, state)
    VALUES (actor, task_id_fixture, 1, 'PENDING');
    INSERT INTO task_automation.task_revision(owner_id, task_id, revision, operation, target_id, parameters_digest, expires_at)
    VALUES (actor, task_id_fixture, 1, 'jobs.profile.review', profile, repeat('a',64), CURRENT_TIMESTAMP + interval '1 hour');
    SET CONSTRAINTS ALL IMMEDIATE;

    INSERT INTO task_automation.profile_preparation(owner_id,profile_id,preparation_day,evidence_version,proposal,task_id)
    VALUES (actor,profile,fixture_day,evidence,'{}',task_id_fixture),
           (actor,profile,fixture_day+1,evidence,'{}',NULL);
    INSERT INTO task_automation.profile_completion(owner_id,profile_id,preparation_day,task_id,completed_at)
    VALUES (actor,profile,fixture_day,task_id_fixture,CURRENT_TIMESTAMP);
    BEGIN
        INSERT INTO task_automation.profile_preparation VALUES (actor,profile,fixture_day,evidence,'{}',NULL);
        RAISE EXCEPTION 'Duplicate daily preparation was accepted';
    EXCEPTION WHEN unique_violation THEN NULL; END;
    BEGIN
        INSERT INTO task_automation.profile_completion VALUES (actor,profile,fixture_day,task_id_fixture,CURRENT_TIMESTAMP);
        RAISE EXCEPTION 'Duplicate completion was accepted';
    EXCEPTION WHEN unique_violation THEN NULL; END;
    BEGIN
        INSERT INTO task_automation.profile_preparation VALUES (actor,profile,fixture_day+2,evidence,'{}',task_id_fixture);
        RAISE EXCEPTION 'A review task was reused on another day';
    EXCEPTION WHEN unique_violation THEN NULL; END;
    BEGIN
        INSERT INTO task_automation.profile_preparation VALUES (gen_random_uuid(),profile,fixture_day,evidence,'{}',task_id_fixture);
        RAISE EXCEPTION 'Cross-owner task binding was accepted';
    EXCEPTION WHEN foreign_key_violation THEN NULL; END;
    BEGIN
        INSERT INTO task_automation.profile_completion VALUES (actor,profile,fixture_day+1,missing_task,CURRENT_TIMESTAMP);
        RAISE EXCEPTION 'Completion without matching reviewed task was accepted';
    EXCEPTION WHEN foreign_key_violation THEN NULL; END;
    BEGIN
        INSERT INTO task_automation.profile_preparation VALUES (actor,profile,fixture_day+2,evidence,'[]',NULL);
        RAISE EXCEPTION 'Non-object proposal was accepted';
    EXCEPTION WHEN check_violation THEN NULL; END;
END;
$test$;
ROLLBACK;
