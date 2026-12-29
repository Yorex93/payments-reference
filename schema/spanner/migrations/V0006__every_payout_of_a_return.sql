-- Every transfer that tried to pay a return, and which of them turned out to be paid after it had
-- failed. NULL on returns from before this release and on scheme returns.
ALTER TABLE credit_returns ADD COLUMN IF NOT EXISTS payouts JSON;
