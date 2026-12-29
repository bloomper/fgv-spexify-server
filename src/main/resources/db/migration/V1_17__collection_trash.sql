-- Collections go to the trash like albums: one that was deleted, or merged into another, can be restored.
ALTER TABLE album_collection
    ADD COLUMN trashed_at DATETIME(6) NULL AFTER description;
