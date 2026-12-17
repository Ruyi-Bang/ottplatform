-- Apply only after source-only backend and ingestion worker have deployed.
BEGIN;
DROP VIEW starcloset_ingestion.photo_import_queue;
ALTER TABLE starcloset_ingestion.candidate DROP COLUMN photo_credit_hint, DROP COLUMN license_hint, DROP COLUMN license_url;
CREATE VIEW starcloset_ingestion.photo_import_queue AS
 SELECT c.candidate_key,c.source_url,c.image_url
 FROM starcloset_ingestion.candidate c
 WHERE c.source_key='wikimedia-commons' AND c.review_status IN ('PENDING','ACCEPTED')
 AND c.rights_status<>'REJECTED' AND c.catalog_event_id IS NULL
 AND NOT EXISTS (SELECT 1 FROM starcloset_ingestion.imported_photo p WHERE p.candidate_key=c.candidate_key);
GRANT SELECT ON starcloset_ingestion.photo_import_queue TO starcloset_ingestion_worker;
ALTER TABLE public.starcloset_event_draft DROP COLUMN photo_credit, DROP COLUMN media_rights;
ALTER TABLE public.starcloset_source_photo DROP COLUMN photo_credit, DROP COLUMN media_rights;
ALTER TABLE public.starcloset_published_item DROP COLUMN photo_credit;
UPDATE public.starcloset_work_draft SET payload=(payload::jsonb - ARRAY['photoCredit','mediaRights','photoCreditHint','licenseHint','licenseUrl','photoCredits']
 #- '{eventEdit,photoCredit}' #- '{eventEdit,mediaRights}'
 #- '{relatedLook,photoCredit}' #- '{relatedLook,mediaRights}'
 #- '{preview,photo,photoCredit}' #- '{preview,photo,mediaRights}'
 #- '{reusedPhoto,photo,photoCredit}' #- '{reusedPhoto,photo,mediaRights}'
 #- '{original,preview,photo,photoCredit}' #- '{original,preview,photo,mediaRights}'
 #- '{intakeCandidate,photoCreditHint}' #- '{intakeCandidate,licenseHint}' #- '{intakeCandidate,licenseUrl}')::text
 WHERE payload ~ '"(photoCredit|mediaRights|photoCreditHint|licenseHint|licenseUrl|photoCredits)"' AND pg_input_is_valid(payload,'jsonb');
COMMIT;
