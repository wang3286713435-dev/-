-- V127: Clean legacy RESUMABLE_UPLOAD placeholder stored in data_file_resources.discipline / business_tag
-- Pure DML cleanup (no DDL, zero table lock, 100% backward compatible with previous JARs).

UPDATE data_file_resources
SET business_tag = NULL
WHERE UPPER(TRIM(business_tag)) = 'RESUMABLE_UPLOAD';

UPDATE data_file_resources
SET storey_label = COALESCE(
        NULLIF(TRIM(storey_label), ''),
        CASE
            WHEN original_name REGEXP '(^|[^A-Za-z0-9])B[1-9][0-9]?($|[^A-Za-z0-9])'
                THEN UPPER(REGEXP_SUBSTR(original_name, 'B[1-9][0-9]?'))
            WHEN original_name REGEXP '(^|[^A-Za-z0-9])F[1-9][0-9]?($|[^A-Za-z0-9])'
                THEN UPPER(REGEXP_SUBSTR(original_name, 'F[1-9][0-9]?'))
            WHEN original_name REGEXP '(^|[^A-Za-z0-9])[1-9][0-9]?F($|[^A-Za-z0-9])'
                THEN UPPER(REGEXP_SUBSTR(original_name, '[1-9][0-9]?F'))
            ELSE NULL
        END
    ),
    discipline = CASE
        WHEN file_kind <> 'MODEL' THEN NULL
        WHEN original_name LIKE '%消防%' OR original_name LIKE '%喷淋%' OR original_name LIKE '%防排烟%'
            THEN 'FIRE_PROTECTION'
        WHEN original_name LIKE '%暖通%' OR original_name LIKE '%通风%' OR original_name LIKE '%空调%'
            OR UPPER(original_name) REGEXP '(^|[^A-Za-z0-9])(HVAC|VENT)($|[^A-Za-z0-9])'
            THEN 'HVAC'
        WHEN original_name LIKE '%给排水%' OR original_name LIKE '%给水%' OR original_name LIKE '%排水%' OR original_name LIKE '%水暖%'
            THEN 'PLUMBING'
        WHEN original_name LIKE '%电气%' OR original_name LIKE '%强电%' OR original_name LIKE '%弱电%' OR original_name LIKE '%照明%'
            THEN 'ELECTRICAL'
        WHEN original_name LIKE '%智能化%' OR original_name LIKE '%楼控%' OR original_name LIKE '%安防%'
            OR UPPER(original_name) REGEXP '(^|[^A-Za-z0-9])(BMS|BAS|ELV)($|[^A-Za-z0-9])'
            THEN 'INTELLIGENT'
        WHEN original_name LIKE '%机电%' OR original_name LIKE '%综合%' OR original_name LIKE '%合模%'
            OR original_name REGEXP '[0-9]+[[:space:]~-]+[0-9]+轴'
            OR UPPER(original_name) REGEXP '(^|[^A-Za-z0-9])(MEP|COMB)($|[^A-Za-z0-9])'
            THEN 'GENERAL'
        WHEN original_name LIKE '%结构%' OR original_name LIKE '%土建%'
            OR UPPER(REGEXP_REPLACE(original_name, '\\([0-9]+\\)', '')) REGEXP '(^|[^A-Za-z0-9])(S|STR|STRUCT|STRUCTURE)($|[^A-Za-z0-9])'
            THEN 'STRUCTURE'
        WHEN original_name LIKE '%建筑%'
            OR UPPER(REGEXP_REPLACE(original_name, '\\([0-9]+\\)', '')) REGEXP '(^|[^A-Za-z0-9])(ARCH|ARCHITECTURE)($|[^A-Za-z0-9])'
            THEN 'ARCHITECTURE'
        ELSE NULL
    END
WHERE UPPER(TRIM(discipline)) = 'RESUMABLE_UPLOAD';
