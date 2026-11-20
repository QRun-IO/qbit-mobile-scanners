-- Copyright (c) 2026 Kingsrook, LLC
-- SPDX-License-Identifier: Apache-2.0

-- PostgreSQL 17 fresh-install schema for Mobile Scanners: the final state of db/mobile-scanners-h2.sql (the H2 file carries
-- the upgrade history of older installs, written with H2-only syntax). Physical names are the metadata names, quoted,
-- and quoted, because QQQ quotes every identifier it issues (case preserved). Idempotent, run by the schema owner
-- (never the runtime role), which then needs SELECT, INSERT, UPDATE and DELETE on these tables.
-- mobileScan.aimIdentifier and rawDataBase64 are the Extension 1.5 optional exact capture metadata (NULL = absent).

CREATE TABLE IF NOT EXISTS "mobileDevice" (
   id VARCHAR(36) PRIMARY KEY,
   "installationId" VARCHAR(200) NOT NULL,
   "displayName" VARCHAR(200),
   manufacturer VARCHAR(200),
   model VARCHAR(200),
   "osVersion" VARCHAR(200),
   "appVersion" VARCHAR(200),
   status VARCHAR(200) NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REVOKED')),
   "enrolledBy" VARCHAR(200) NOT NULL,
   "approvedBy" VARCHAR(200),
   "enrolledAt" TIMESTAMP WITH TIME ZONE NOT NULL,
   "approvedAt" TIMESTAMP WITH TIME ZONE,
   "shortName" VARCHAR(32) NOT NULL,
   description VARCHAR(2000),
   "lastSeenAt" TIMESTAMP WITH TIME ZONE,
   "locationStatus" VARCHAR(30),
   latitude NUMERIC(12,8),
   longitude NUMERIC(12,8),
   "accuracyMeters" NUMERIC(18,4),
   "locationCapturedAt" TIMESTAMP WITH TIME ZONE,
   "locationReceivedAt" TIMESTAMP WITH TIME ZONE
);
CREATE UNIQUE INDEX IF NOT EXISTS mobileDevice_shortName ON "mobileDevice"("shortName");
CREATE INDEX IF NOT EXISTS mobileDevice_lastSeenAt ON "mobileDevice"("lastSeenAt");

CREATE TABLE IF NOT EXISTS "mobileDeviceCredential" (
   id VARCHAR(36) PRIMARY KEY,
   "tokenHash" VARCHAR(64) NOT NULL
);

CREATE TABLE IF NOT EXISTS "mobileScan" (
   id VARCHAR(64) PRIMARY KEY,
   "deviceId" VARCHAR(200) NOT NULL REFERENCES "mobileDevice"(id),
   "eventId" VARCHAR(200) NOT NULL,
   "userId" VARCHAR(200) NOT NULL,
   "appId" VARCHAR(200) NOT NULL,
   "processName" VARCHAR(200) NOT NULL,
   barcode VARCHAR(4096) NOT NULL,
   symbology VARCHAR(200),
   "scanSource" VARCHAR(200),
   manufacturer VARCHAR(200),
   model VARCHAR(200),
   "osVersion" VARCHAR(200),
   "appVersion" VARCHAR(200),
   "capturedAt" TIMESTAMP WITH TIME ZONE NOT NULL,
   "receivedAt" TIMESTAMP WITH TIME ZONE NOT NULL,
   "aimIdentifier" VARCHAR(3),
   "rawDataBase64" VARCHAR(10924)
);

CREATE TABLE IF NOT EXISTS "mobileSession" (
   id VARCHAR(36) PRIMARY KEY,
   "deviceId" VARCHAR(36) NOT NULL REFERENCES "mobileDevice"(id),
   "userId" VARCHAR(200) NOT NULL,
   status VARCHAR(20) NOT NULL CHECK (status IN ('ACTIVE', 'ENDED')),
   "startedAt" TIMESTAMP WITH TIME ZONE NOT NULL,
   "lastSeenAt" TIMESTAMP WITH TIME ZONE NOT NULL,
   "endedAt" TIMESTAMP WITH TIME ZONE,
   "endedBy" VARCHAR(200),
   "endReason" VARCHAR(200),
   foreground BOOLEAN,
   "screenAvailable" BOOLEAN,
   "captureBlockedReason" VARCHAR(80),
   "appName" VARCHAR(200),
   "processName" VARCHAR(200),
   "processInstanceId" VARCHAR(200),
   "stepName" VARCHAR(200),
   "screenLabel" VARCHAR(200),
   "lastAction" VARCHAR(80),
   "errorCode" VARCHAR(80),
   "traceId" VARCHAR(100),
   "authCleanupStatus" VARCHAR(80),
   "authCleanupAt" TIMESTAMP WITH TIME ZONE,
   "captureMode" VARCHAR(20) DEFAULT 'APP_CONTENT'
);
CREATE INDEX IF NOT EXISTS mobileSession_device ON "mobileSession"("deviceId", "startedAt");

CREATE TABLE IF NOT EXISTS "mobileSessionBinding" (
   id VARCHAR(64) PRIMARY KEY,
   "sessionId" VARCHAR(36) NOT NULL UNIQUE REFERENCES "mobileSession"(id),
   "coreSessionUuid" VARCHAR(200) NOT NULL
);

-- Standard create and modify dates on every table (also the upgrade for databases made by an earlier release). Nullable with a
-- default of now(), so a previous release that does not write them keeps working while it runs against the same database.
-- ADD COLUMN without a default and SET DEFAULT are catalog-only changes: no table rewrite. The two UPDATE statements per table
-- then fill existing rows with the table's own creation time where it has one, else the time of this migration (they touch no
-- rows on a fresh install, and a large mobileScan may be filled in batches instead).
ALTER TABLE "mobileDevice" ADD COLUMN IF NOT EXISTS "createDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileDevice" ADD COLUMN IF NOT EXISTS "modifyDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileDevice" ALTER COLUMN "createDate" SET DEFAULT now();
ALTER TABLE "mobileDevice" ALTER COLUMN "modifyDate" SET DEFAULT now();
UPDATE "mobileDevice" SET "createDate" = "enrolledAt" WHERE "createDate" IS NULL;
UPDATE "mobileDevice" SET "modifyDate" = COALESCE("lastSeenAt", "enrolledAt") WHERE "modifyDate" IS NULL;
ALTER TABLE "mobileDeviceCredential" ADD COLUMN IF NOT EXISTS "createDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileDeviceCredential" ADD COLUMN IF NOT EXISTS "modifyDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileDeviceCredential" ALTER COLUMN "createDate" SET DEFAULT now();
ALTER TABLE "mobileDeviceCredential" ALTER COLUMN "modifyDate" SET DEFAULT now();
UPDATE "mobileDeviceCredential" SET "createDate" = now() WHERE "createDate" IS NULL;
UPDATE "mobileDeviceCredential" SET "modifyDate" = "createDate" WHERE "modifyDate" IS NULL;
ALTER TABLE "mobileScan" ADD COLUMN IF NOT EXISTS "createDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileScan" ADD COLUMN IF NOT EXISTS "modifyDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileScan" ALTER COLUMN "createDate" SET DEFAULT now();
ALTER TABLE "mobileScan" ALTER COLUMN "modifyDate" SET DEFAULT now();
UPDATE "mobileScan" SET "createDate" = "receivedAt" WHERE "createDate" IS NULL;
UPDATE "mobileScan" SET "modifyDate" = "receivedAt" WHERE "modifyDate" IS NULL;
ALTER TABLE "mobileSession" ADD COLUMN IF NOT EXISTS "createDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileSession" ADD COLUMN IF NOT EXISTS "modifyDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileSession" ALTER COLUMN "createDate" SET DEFAULT now();
ALTER TABLE "mobileSession" ALTER COLUMN "modifyDate" SET DEFAULT now();
UPDATE "mobileSession" SET "createDate" = "startedAt" WHERE "createDate" IS NULL;
UPDATE "mobileSession" SET "modifyDate" = COALESCE("endedAt", "lastSeenAt", "startedAt") WHERE "modifyDate" IS NULL;
ALTER TABLE "mobileSessionBinding" ADD COLUMN IF NOT EXISTS "createDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileSessionBinding" ADD COLUMN IF NOT EXISTS "modifyDate" TIMESTAMP WITH TIME ZONE;
ALTER TABLE "mobileSessionBinding" ALTER COLUMN "createDate" SET DEFAULT now();
ALTER TABLE "mobileSessionBinding" ALTER COLUMN "modifyDate" SET DEFAULT now();
UPDATE "mobileSessionBinding" SET "createDate" = now() WHERE "createDate" IS NULL;
UPDATE "mobileSessionBinding" SET "modifyDate" = "createDate" WHERE "modifyDate" IS NULL;
