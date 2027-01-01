-- Every link to a file of the old bucket, in whatever table it stands, gets the new address. All or nothing.
-- old and new: the two addresses; change: yes or no. The last line is the number of fields that still have an old link.
BEGIN;
SELECT set_config('move.old', :'old', true), set_config('move.new', :'new', true), set_config('move.change', :'change', true);

CREATE FUNCTION pg_temp.folders(value text, before_it text, after_it text) RETURNS text LANGUAGE sql IMMUTABLE AS $$
    SELECT replace(replace(replace(replace(replace(value,
        before_it || 'call-recordings/', after_it || 'call-recording/'),
        before_it || 'documents/', after_it || 'client-documents/'),
        before_it || 'avatars/', after_it || 'staff-user-asserts/'),
        before_it || 'chat/', after_it || 'chat-files/'),
        before_it || 'tones/', after_it || 'reminder-tones/')
$$;

CREATE TEMP TABLE still (fields bigint) ON COMMIT DROP;

DO $$
DECLARE
    old text := current_setting('move.old');
    new text := current_setting('move.new');
    change boolean := current_setting('move.change') = 'yes';
    field record;
    found_old bigint;
    total bigint := 0;
BEGIN
    FOR field IN
        SELECT c.table_name AS t, c.column_name AS c, c.udt_name AS kind
        FROM information_schema.columns c
        JOIN information_schema.tables b USING (table_schema, table_name)
        WHERE c.table_schema = 'public' AND b.table_type = 'BASE TABLE' AND c.is_generated = 'NEVER'
          AND c.udt_name IN ('text', 'varchar', 'bpchar', 'json', 'jsonb') AND c.table_name NOT LIKE 'databasechangelog%'
    LOOP
        IF change THEN
            EXECUTE format('UPDATE public.%I SET %I = replace(pg_temp.folders(%I::text, $1, $2), $1, $2)::%s WHERE strpos(%I::text, $1) > 0',
                field.t, field.c, field.c, field.kind, field.c) USING old || '/', new || '/';
            -- The name of the file alone, kept beside some links
            IF field.c IN ('recording_key', 'file_key') THEN
                EXECUTE format('UPDATE public.%I SET %I = pg_temp.folders(''/'' || %I, ''/'', '''') WHERE %I ~ ''^(call-recordings|tones)/''',
                    field.t, field.c, field.c, field.c);
            END IF;
        END IF;
        EXECUTE format('SELECT count(*) FROM public.%I WHERE strpos(%I::text, $1) > 0', field.t, field.c) INTO found_old USING old || '/';
        total := total + found_old;
    END LOOP;
    INSERT INTO still VALUES (total);
END $$;

SELECT fields FROM still;
COMMIT;
