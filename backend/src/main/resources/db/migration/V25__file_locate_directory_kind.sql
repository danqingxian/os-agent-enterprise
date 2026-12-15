-- Allow the portable file locator to discover an existing parent directory
-- before creating a new file inside it.  Default remains file for compatibility.
UPDATE tools
SET input_schema = '{"path":"locate roots optional","name":"required glob","kind":"file|directory|any, default file"}',
    updated_at = CURRENT_TIMESTAMP
WHERE name = 'os.file.locate';
