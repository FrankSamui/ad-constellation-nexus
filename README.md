# AD Constellation Nexus

AD Constellation Nexus is a self-hosted research platform for managing patient records, structural MRI examinations, CorrVoxel GNN predictions and PDF reports. The web interface supports English and Simplified Chinese.

## Start with Docker Compose

Install Docker Engine or Docker Desktop with Docker Compose. Run the following commands from the repository root.

```bash
git clone https://github.com/FrankSamui/ad-constellation-nexus.git
cd ad-constellation-nexus
cp .env.example .env
```

In `.env`, set unique values for `ADNC_DB_ROOT_PASSWORD`, `ADNC_DB_PASSWORD` and `ADNC_ADMIN_PASSWORD`. The initial administrator password must be at least eight characters and contain letters and numbers. On first startup, the backend initializes the schema and creates the administrator.

### Install model bundles

Copy the required runtime model directories from the [AD Constellation repository](https://github.com/FrankSamui/ad-constellation) into `inference-python/models/`. For example, copy `model/pmci_smci` to `inference-python/models/pmci_smci`. Preserve the `classifier/` and `cluster_similarity/` subdirectories. Use model bundles from a trusted source.

For Chinese PDF output, configure `ADNC_REPORT_FONT_PATH` to a PDFBox-compatible font with Simplified Chinese glyphs. For Compose, place the font under `frontend-vue/public/fonts/` and use its path inside `/app/resources/fonts/`.

```bash
docker compose up --build -d
docker compose ps
```

Open `http://localhost:5173` and sign in as `admin` using the password from `.env`. Set `ADNC_ADMIN_USERNAME` in `.env` to choose a different username before first startup. Choose **English** or **简体中文** on the sign-in screen or in the application header. English is selected on first visit, and subsequent visits use the browser’s saved preference.

### Deploy on a server

Use the same Compose file and set the host port and storage paths in your environment file. For an existing installation, reuse the paths that contain its database and records. The following example uses the previous production layout.

```dotenv
ADNC_HTTP_PORT=80
ADNC_MYSQL_DATA=/data/adnc/mysql
ADNC_MODELS_DIR=/data/adnc/models
ADNC_STORAGE_DIR=/data/adnc/storage
```

Set `ADNC_CORS_ALLOWED_ORIGINS` and `ADNC_PYTHON_CORS_ORIGINS` to the deployment origin. Run `docker compose up --build -d` with `.env`, or `docker compose --env-file .env.prod up --build -d` to use an existing production environment file with these settings.

## Analyze a case

1. In **Patients**, add a patient with a unique patient ID and open the record.
2. Under **Tabular features**, enter a dated record or import an Excel workbook. Use the selected model’s `feature_columns.json` for the feature names. Review the import preview before confirming.
3. Under **Imaging data**, upload the original T1-weighted NIfTI, matching CAT12 modulated gray matter image and deformation field. Keep matching stems, for example `case001.nii`, `mwp1case001.nii` and `y_case001.nii`. Wait for validation.
4. Select **New prediction**, then choose the MRI examination, model and explanation precision. Review the matching feature record and complete the required inputs. Nexus searches for dated feature records within 30 days of the MRI examination.
5. In **Predictions**, open the completed result to review the predicted class, confidence, attribution summaries and MRI visualization.
6. Choose **Generate PDF report** from the result page. Download the PDF there or in **Reports**.

Administrators can add users and synchronize the model registry from **Administration**. Start the inference service with the new model directories in place before synchronizing.

## Run locally from source

Use MySQL, JDK 21 or later with Maven, Python 3.12 and Node.js 20 or later. Create the local database using `scripts/create-database.sql`. Set `ADNC_DB_URL`, `ADNC_DB_USERNAME`, `ADNC_DB_PASSWORD`, `ADNC_ADMIN_USERNAME` and `ADNC_ADMIN_PASSWORD` in the backend process environment. The database user must be able to create and update tables in the Nexus database.

Run each service in a separate terminal.

| Service | Working directory | Commands |
| --- | --- | --- |
| Inference | `inference-python` | Create and activate a virtual environment. Run `python -m pip install -r requirements.txt` and `python run.py`. |
| API | `backend-java` | Run `mvn spring-boot:run`. |
| Web | `frontend-vue` | Run `npm ci` and `npm run dev`. |

The web application runs on port 5173 and proxies API requests to port 8080. The inference service listens on port 8000 and exposes a health endpoint at `/health`. Use `docker compose logs --tail=100 backend inference` to diagnose an unavailable service in Compose.

Nexus is intended for research and analytical assistance. Clinical diagnosis requires independent evaluation.
