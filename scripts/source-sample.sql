CREATE TABLE mshd_disaster_source (
    source_id BIGINT PRIMARY KEY,
    business_code VARCHAR(36) NOT NULL,
    description VARCHAR(250),
    indicator_value VARCHAR(120),
    unit VARCHAR(20),
    observed_at VARCHAR(40),
    reported_at VARCHAR(40),
    longitude DECIMAL(10, 6),
    latitude DECIMAL(10, 6),
    coordinate_source VARCHAR(120)
);

INSERT INTO mshd_disaster_source
    (source_id, business_code, indicator_value, unit, longitude, latitude, coordinate_source)
VALUES
    (1, '632626200206202105220204001010305001', '35', 'm2', 98.21, 34.62, 'COURSE_SAMPLE');
