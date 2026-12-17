CREATE TABLE IF NOT EXISTS public.starcloset_work_draft (
 owner varchar(255) NOT NULL,
 id uuid NOT NULL,
 revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
 kind varchar(24) NOT NULL CHECK (kind IN ('intake','event-edit','item-edit')),
 label varchar(300) NOT NULL,
 payload text NOT NULL CHECK (octet_length(payload) <= 4000000),
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY (owner,id)
);
CREATE INDEX IF NOT EXISTS starcloset_work_draft_recent ON public.starcloset_work_draft(owner,updated_at DESC);
CREATE TABLE IF NOT EXISTS public.starcloset_work_draft_asset (
 owner varchar(255) NOT NULL,
 draft_id uuid NOT NULL,
 id uuid NOT NULL,
 media_type varchar(32) NOT NULL CHECK (media_type IN ('image/jpeg','image/png')),
 content bytea NOT NULL CHECK (octet_length(content) BETWEEN 1 AND 5242880),
 PRIMARY KEY(owner,draft_id,id),
 FOREIGN KEY(owner,draft_id) REFERENCES public.starcloset_work_draft(owner,id) ON DELETE CASCADE
);
