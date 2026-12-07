DO $setup$
BEGIN
    EXECUTE format('CREATE ROLE moodle LOGIN PASSWORD %L', trim(pg_read_file('/run/secrets/db_runtime')));
END
$setup$;
ALTER DATABASE moodle OWNER TO moodle;
REVOKE CONNECT ON DATABASE moodle FROM PUBLIC;
