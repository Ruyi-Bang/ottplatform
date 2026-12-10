# Duplicate photograph review prototype

This offline helper compares exact encoded SHA-256 hashes and conservative whole-image perceptual signatures. It does not perform facial recognition, identify celebrities, search photos, or send media to external providers. Re-encoded/resized matches are suggestions, not proof; never delete or reject on a perceptual match alone.

Current scope is isolated regression fixtures only. Production integration still requires bounded authorized comparisons scoped to the selected celebrity, persistent fingerprint indexing and migration review, concurrent-upload handling, old-photo backfill with safe storage reads, and an editor workflow to reuse a known photograph or review an uncertain match. Existing photographs are untouched. No provider settings or database permissions change. Test on permitted real-source fixtures before claiming production detection accuracy.

The dependency-free Java 21 fixture suite runs in PR validation, and the same cases are selected by the backend Docker regression gate when the feature is eventually merged.
