-- 시나리오3 일주일 사용자
-- 가계부를 쓴 지 일주일(12/4~12/10): 기록이 적을 때 가짜 설명이 안 뜨고 안내 카드가 나오는지 확인
-- 사용법: BE/demo/README.md 참고. 실행하면 :uid 사용자의 가계부/일정을 지우고 이 시나리오로 채운다.
BEGIN;
DELETE FROM finance_transactions WHERE user_id = :'uid';
DELETE FROM job_events WHERE user_id = :'uid';
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0001-' || left(md5(:'uid'),6), :'uid', '2026-12-04', 'expense', 'food', 9000, '점심', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0002-' || left(md5(:'uid'),6), :'uid', '2026-12-04', 'expense', 'food', 5000, '카페', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0003-' || left(md5(:'uid'),6), :'uid', '2026-12-05', 'expense', 'food', 12000, '저녁', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0004-' || left(md5(:'uid'),6), :'uid', '2026-12-05', 'expense', 'transport', 15000, '지하철·버스', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0005-' || left(md5(:'uid'),6), :'uid', '2026-12-06', 'expense', 'food', 8500, '점심', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0006-' || left(md5(:'uid'),6), :'uid', '2026-12-06', 'expense', 'food', 5500, '카페', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0007-' || left(md5(:'uid'),6), :'uid', '2026-12-07', 'expense', 'food', 11000, '저녁', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0008-' || left(md5(:'uid'),6), :'uid', '2026-12-07', 'expense', 'shopping', 38000, '후드티', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0009-' || left(md5(:'uid'),6), :'uid', '2026-12-08', 'expense', 'food', 13000, '점심', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0010-' || left(md5(:'uid'),6), :'uid', '2026-12-08', 'expense', 'transport', 22000, '택시', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0011-' || left(md5(:'uid'),6), :'uid', '2026-12-09', 'expense', 'food', 9500, '점심', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0012-' || left(md5(:'uid'),6), :'uid', '2026-12-09', 'expense', 'food', 4500, '카페', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0013-' || left(md5(:'uid'),6), :'uid', '2026-12-09', 'income', 'salary', 110000, '알바', false);
INSERT INTO finance_transactions (id,user_id,occurred_on,type,category,amount,memo,deduct_from_available_cash) VALUES ('s3-0014-' || left(md5(:'uid'),6), :'uid', '2026-12-10', 'expense', 'food', 10000, '점심', false);
UPDATE user_profiles SET available_cash = 500000, monthly_income = 900000 WHERE user_id = :'uid';
COMMIT;
