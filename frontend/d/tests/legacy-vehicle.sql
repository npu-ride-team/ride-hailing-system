-- 仅供 team-sharing.mjs 的内存库复现老版本绑定。此账号不能登录。
INSERT INTO
  ride_users (username, password_hash, role, approved)
VALUES
  ('legacy_archive', 'disabled', 'DRIVER', TRUE);

INSERT INTO
  driver_eligibility (driver_id, plate_no, vehicle_type)
SELECT
  id,
  '陕A09017',
  'ECONOMY'
FROM
  ride_users
WHERE
  username = 'legacy_archive';
