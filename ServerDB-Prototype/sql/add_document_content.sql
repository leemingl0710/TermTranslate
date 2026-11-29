USE student_learning_db;

-- Run once on databases initialized before the content column was added.
ALTER TABLE documents ADD COLUMN content MEDIUMTEXT CHARACTER SET utf8mb4;
