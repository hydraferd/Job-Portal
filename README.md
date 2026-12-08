# Job Portal — Backend + Angular UI (Phases 1, 2 and 4)

Java 21, Spring Boot 3.3, PostgreSQL, Flyway, JPA, Jsoup, springdoc. **No authentication** (by request):
do not expose it publicly without an IP restriction or gateway; it stores personal data and encrypted credentials.

## Status — read first
- Angular frontend: **built successfully** by the author (`ng build`, Angular 18 + Material).
- Backend verified with `mvn clean test` in this workspace.
- This is NOT the full original spec; see "Not in this release".

## What works
- Angular UI (served by Spring Boot at `/`): Dashboard (totals, company-wise stats), Jobs (filter, pagination, scores), Companies (CRUD),
  Profile & Resume (fetch from URL / upload / download), Credentials (masked), Scheduler & Logs (history, run now, per-run log)
- Discovery runs every 2h locally and on Render (`APP_SCHEDULER_CRON`), processing up to 10 companies concurrently with staggered starts; Render's self-awake ping is disabled. Manual trigger `POST /api/runs/trigger` remains available; history `GET /api/runs`
- Infosys India, Capgemini India, Mphasis India, LTIMindtree India, Vodafone Idea India, Cisco, NTT DATA, JPMorgan Chase, Zensar Technologies, Hexaware Technologies, Nokia, EXL, Kotak Mahindra Bank, Nike, AVEVA, Genpact, Mastercard, American Express Global Business Travel, T-Mobile, CVS Health, Wells Fargo, PUMA, BD India, Syneos Health, ReSource Pro, Assurant, RTX, Pfizer, Medtronic, Johnson & Johnson, Ensemble Health Partners, Expedia Group, Ciena, BlackRock, Adobe, Fidelity International, Fractal, S&P Global, Barclays, Fiserv, Cadence, Gartner, Concentrix, IQVIA, JLL, Schneider Electric, HPE, PwC, Accenture, Teleperformance, NVIDIA, Motorola Solutions, Deutsche Bank, MongoDB, Sumo Logic, Capco, Tide, Airbnb, Zscaler, Okta, Twilio, Cloudflare, Insurity India, Zinnia, ICG Medical, Payoneer, Paytm, Paytm Payments Services, Welo Global, Eurofins, Renesas Electronics, ixigo, NielsenIQ, Snowflake, G2, Commure, Passage, Level AI, Apna, Rentokil Initial, and Infopro Learning are created and enabled automatically at startup and before every discovery run; MakeMyTrip and Airtel Africa are removed on startup and AT&T is disabled
- Discovery via public read-only job-board feeds: Greenhouse, Lever, Ashby, SmartRecruiters, Oracle Recruiting, Workday, Workable, Recruitee, Personio, Infosys India, Capgemini India, Mphasis India, LTIMindtree India, Vodafone Idea India, Cisco global careers, and NTT DATA global SuccessFactors careers; the adidas, AT&T, and MakeMyTrip feeds are deliberately disabled/removed
- Strategy (`JobConnector`) + Factory (`ConnectorFactory`); add a platform by adding one `@Component`
- Matching requires a matching role and location, at least one profile skill when skills are configured, and compatible stated experience. Skill coverage contributes proportionally to the score, so the saved threshold controls how much coverage is sufficient.
- The Jobs screen defaults to Matched results; All, Below threshold, and an Indian service MNCs view remain available as explicit filters
- Matched jobs (including the Indian service MNCs view) use the current saved profile threshold. Role/location mismatches score zero; jobs with no matching profile skill or insufficient required experience remain ineligible. Skill coverage otherwise contributes proportionally to the score, so lowering the threshold can include jobs with partial skill coverage without rerunning discovery. Changing the threshold never changes a job's numeric score.
- The Profile Keywords page analyzes recent pulled job descriptions, shows how often each saved profile skill is absent and its per-job score impact, and suggests frequently seen skills missing from the profile
- The Profile page's Job freshness (days) setting defaults to 10 and controls the maximum posting age for discovery, matching, job lists, company opening counts, and keyword suggestions. It accepts any positive whole number supported by the API. When a posting date is absent, first discovery date is used. Mphasis and LTIMindtree stop scanning newest-first feeds at the first stale posting; NTT DATA uses its explicitly date-descending feed and stops after a fully stale page. Workday listings are date-filtered before detail retrieval, but pagination continues because sort order is not guaranteed across boards. SmartRecruiters and MakeMyTrip filter stale and profile-incompatible titles before requesting details. Capgemini's listing API has no reliable posting date, so its connector verifies the official detail date only for titles compatible with the saved profile and caches recently verified stale IDs during the process lifetime. HTTP GET/POST requests use 10-second connect and 30-second read timeouts with configured retries; MakeMyTrip's listing request is limited to one retry to bound endpoint timeouts.
- Full job descriptions are fetched from the supported public feeds before matching
- Cisco's public careers feed is paginated over at most the first 200 listings; listing posting dates filter out old roles before detail pages are fetched
- Connector HTTP requests retry transient network failures and HTTP 408/429/5xx up to 3 times, waiting at least 3 seconds plus jitter and honoring `Retry-After`; permanent client errors are returned immediately
- Profile changes re-score jobs already stored in the database
- Profile, resume fetch (Google Drive "anyone with link" or direct URL) / upload / download
- AES-256-GCM encrypted default portal password and per-platform credentials (never returned; shown as `********`)
- Swagger UI `/swagger-ui.html`, health `/actuator/health`, capability matrix `GET /api/platforms`

## Not in this release
- Registration, login, form filling, submission, manual-action queue, approval modes (Phase 3)
- UI screens for Notifications and Manual approvals (no backend for them yet); dashboard counts for applied/successful/failed/pending/duplicate applications
- Email alerts/reports, AI matching and cover letters (Phase 5)
- LinkedIn, Naukri, and Instahyre have no documented public job-search API or authorized feed verified for this integration; they are not scraped or called through private endpoints. Add them only with official API/feed access.
- Oracle Recruiting supports public Oracle Candidate Experience job sites; JPMorgan Chase is built in. Other Oracle HCM endpoints that require authentication and generic SuccessFactors configurations are not supported.
- TCS iBegin's public search API returned HTTP 403; Wipro's RSS feed stamped all 20 sampled entries with the same feed-generation date; Persistent's official listings timed out in direct access checks; Cognizant's India page returned mixed-country listings and pagination did not advance consistently. These feeds are not integrated because India scope, pagination, or posting dates could not be verified.
- Bank of America's public listing endpoint reported 132 matches but returned inconsistent pages and its sampled detail link redirected to an SSO error. Verizon and Freecharge also have no verified public feed. Do not enter portal passwords as a workaround.
- Bank of India's official career section currently publishes recruitment notices, results, and PDFs rather than a structured job feed; the latest application windows checked had closed. Individual notices do not provide a reliable, paginated source for current postings and posting dates, so BOI is not integrated.
- Swiss Re's official India page lists open roles, but its public listings and sampled job detail did not provide reliable posting dates; it is excluded to preserve the configured freshness rule. Qualcomm's public Workday job details are indexed, but its tested public search endpoint returned no postings.
- HCLTech's public jobs endpoint returned listings, but the tested page/size parameters were ignored, each response returned only 10 listings, and the listing response lacked full descriptions; it is not integrated because reliable 10-day filtering could not be established. Deutsche Telekom's supplied careers URL returned HTTP 403 during verification.
- JavaScript-rendered custom career pages without a verified public listings/details API are not discovered
- Bharti Airtel India's careers feed could not be validated and is not included; Airtel Africa was removed
- Other NCR career sites checked but not added: Zomato's SmartRecruiters listing had a 2016 release date (fails the freshness rule); Spinny, Urban Company, Cars24, Policybazaar, and Delhivery did not expose a verified compatible public feed in these checks; Ericsson's candidate API test returned 404

## Frontend
Prebuilt output is committed in `src/main/resources/static`, so `mvn spring-boot:run` serves the UI. Docker rebuilds it from `frontend/`.
Develop the UI: `cd frontend && npm ci && npm start` (proxies `/api` to localhost:8080); rebuild into the jar with `npx ng build`.

## Run locally
    cp .env.example .env          # set APP_ENCRYPTION_KEY
    docker compose up --build     # http://localhost:8080/swagger-ui.html
Without Docker: start Postgres, then `SPRING_PROFILES_ACTIVE=dev mvn spring-boot:run`.
Tests: `mvn test`.
Render discovery is enabled with `APP_SCHEDULER_ENABLED=true` and runs every two hours. Keep `APP_RENDER_KEEP_AWAKE_ENABLED=false` to disable the self-awake API ping.

## Configure
    PUT  /api/profile      {"fullName":"..","email":"..","experienceYears":5,"skills":"java,spring boot",
                            "locations":"bengaluru,remote","roles":"java developer,backend developer",
                            "expectedCtc":"..","noticePeriodDays":30,"minMatchScore":60,
                            "resumeUrl":"https://drive.google.com/file/d/<id>/view","defaultPortalPassword":".."}
    POST /api/companies    {"name":"Acme","platform":"GREENHOUSE","boardToken":"acme"}
    POST /api/companies    {"name":"Hugging Face","platform":"WORKABLE","boardToken":"huggingface"}
    POST /api/companies    {"name":"Personio","platform":"PERSONIO","boardToken":"personio"}
    POST /api/companies    {"name":"Tellent","platform":"RECRUITEE","boardToken":"jobs"}
    POST /api/companies    {"name":"JPMorgan Chase","platform":"ORACLE_RECRUITING","careersUrl":"https://jpmc.fa.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1001/jobs?location=India"}
    POST /api/profile/resume/fetch
    POST /api/runs/trigger

Configure a profile in the UI so pulled jobs can be matched against your experience, skills, roles, and locations. The built-in company feeds listed above are added and enabled automatically; you do not need to create them in **Companies** or enter credentials. Cisco's official global careers search and detail pages are read-only and require no configuration; its worldwide postings are matched against the locations saved in your profile. adidas is intentionally disabled and is not re-enabled by startup or discovery. For Greenhouse, Lever, Ashby, SmartRecruiters, Workable, Recruitee, and Personio, enter the board/company identifier or subdomain shown in the public job-board URL. For other Workday boards, paste the complete `*.myworkdayjobs.com` site URL in **Careers URL**. For other Oracle Recruiting sites, paste the public Candidate Experience jobs URL; add `?location=India` to request India listings.

Oracle Recruiting search/detail endpoints for EXL and Kotak Mahindra Bank were verified with current NCR listings and full job descriptions. The EXL search returned 2,346 total postings, including 74 recent Noida/Gurugram listings in the connector's first 300-result window; Kotak returned 9 recent NCR listings in that window. Paytm and Paytm Payments Services' Lever APIs returned 184 and 1,175 listings, with 6 and 5 recent NCR postings respectively. Genpact's Workday feed returned 1,560 listings and a sampled current Noida job detail; Mastercard and American Express Global Business Travel returned 8 and 7 recent Gurgaon listings in their result windows, with full descriptions. Welo Global had a current Gurgaon Lever listing with a full description. MakeMyTrip's public careers API returned 50 listings; 8 had creation dates inside the 10-day freshness window and 7 of those listed Gurgaon. The sampled job-detail API returned the full description, location, open status, and a structured experience range. Its connector uses the creation timestamp rather than the frequently refreshed update timestamp. Cisco's public Phenom search page returned 1,387 global listings; its embedded listing data and sampled detail pages were accessible without authentication, and detail JSON-LD included full descriptions, locations, and posting dates. The Cisco connector reads a bounded 200-listing window because the global results are not reliably date-sorted. Counts are point-in-time and change as companies update their boards. Zensar, Hexaware, Nokia, Eurofins, Renesas Electronics, Snowflake, and AVEVA were verified in the prior checks, alongside the Gurugram and Noida feeds added across Greenhouse, Ashby, SmartRecruiters, Workable, and Workday. These additions use the same description retrieval, freshness cutoff, and profile matching as other feeds. adidas is disabled after repeated HTTP/2 stream resets. TCS iBegin, Wipro, Persistent, Cognizant, Bank of India, Bank of America, Verizon, Freecharge, Bharti Airtel, and the custom NCR portals above remain unintegrated for the source-specific limitations above. `CUSTOM` only scans static HTML links rather than executing JavaScript.

## Deploy on Render
1. Push to GitHub. 2. Render: New > Blueprint > pick the repo (reads `render.yaml`).
3. Apply. `APP_ENCRYPTION_KEY` is generated; back it up, losing it makes stored secrets unreadable.
4. Open `https://<service>.onrender.com/swagger-ui.html` and configure as above.
The Render blueprint keeps its paid Starter plan and persistent disk, runs discovery every two hours, and disables only the self-awake ping. Free plans can sleep but do not provide persistent disk storage; manual discovery still works when the service is awake.
