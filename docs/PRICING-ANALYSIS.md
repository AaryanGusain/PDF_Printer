# PDF Printer (Smart Printer: Print Scan PDF): pricing analysis

Prepared 1 Jan 2027 for Sameer Sanjeev and Aaryan Gusain. App: `com.widgetpreneur.pdfprinter`, live on Google Play as "Smart Printer: Print Scan PDF".

**How to read this.** Every price below has a source tag:

- **[Phone]** means seen on the paywall inside the app, on Sameer's Galaxy A17, on 1 Jan 2027. The Play account on that phone is an India account, so these prices are in rupees (INR).
- **[Play US]** means the "In-app purchases" price range on the app's US Google Play listing, fetched on 1 Jan 2027. A range only shows the cheapest and dearest product. It does not show each plan.
- **[iOS US]** means the in-app purchase list on the same app's US App Store page, fetched on 1 Jan 2027. The App Store shows a list of in-app purchases that can include older prices and variants, and does not say which is offered today, so treat these as "prices this app has offered", not as proof of today's Android price.
- **[Code]** means read from this repo at `bcd6fdb` (the head of PR #1).
- **[Web]** means an official pricing page or a published report, linked in [Sources](#sources).

Nothing here is invented. Where evidence is weak, the text says so.

---

## 1. Executive summary and recommendation

**Where we are.** PDF Printer sells one subscription, `pdf_printer_premium`, with two plans: **$6.99 a week with a 3-day free trial**, and **$49.99 a year with no trial**. These are the intended US prices: the README says to set them in Play Console, and the debug preview uses them [Code]. The US Play listing shows the in-app purchase range "$6.99 - $49.99", which fits, but a range does not tie a price to a plan [Play US]. Aaryan should confirm the live prices in Play Console. The paywall appears right after onboarding. It is mostly a hard paywall: for a new user who does not pay, the only visible way past it is the small "Open My Files" link, which opens saved files for reading, sharing and managing, but not the tools [Code]. (Restore purchases is for people who already subscribed.) The listing had 10+ downloads and a 4.2 rating on 1 Jan 2027; no review count was shown. Our own paywall was not seen on the phone: the installed copy (version 1.0.0, not installed from Google Play) opened straight to Home.

**What competitors do.**
- Almost every competitor lets people close the paywall and use a free tier. Of the 11 competitor paywalls seen on the phone, all could be closed or skipped.
- The two printer-app paywalls seen (Smart Printer by KMA, Printer App by FirstOrder) and the scanner TapScanner sell **weekly plus yearly**, with weekly preselected. FirstOrder and TapScanner put a **3-day trial on weekly** and show the yearly price **per week**. KMA and FirstOrder have a trial or free-access toggle.
- Big editors and scanners mostly sell **monthly plus yearly**, with 3- or 7-day trials.
- In India, yearly prices mostly sit between ₹2,600 and ₹6,000. Xodo is much cheaper (₹380 a year, ₹76 in a first-year sale). Weekly prices on printer and scanner apps were ₹149 to ₹600.

**The weekly/yearly gap.** At $6.99 a week, a weekly subscriber pays $363.48 over a year. The yearly plan is $49.99, which is **86% cheaper**. On the phone, TapScanner's yearly plan was 61% cheaper than paying weekly for a year, and FirstOrder's 28%. KMA's was 89%, because its weekly price was very high (₹600). A gap this large *may* make the weekly plan look poor value. That is a hypothesis: we have no sales, refund or review data to test it.

**Recommendation (short version).**

| Item | Now | Recommended |
|---|---|---|
| Weekly, US | $6.99, 3-day trial | **$4.99**, keep the 3-day trial |
| Yearly, US | $49.99, no trial | **$39.99**, keep no trial (a yearly trial needs an app change, see section 8) |
| Yearly saving vs paying weekly for a year | 86% | 85% |
| Weekly, India | not seen (check Play Console) | **₹199** |
| Yearly, India | not seen (check Play Console) | **₹2,499** (₹1,499 as a more aggressive launch option) |
| Paywall | mostly hard, small "Open My Files" text link | keep it after onboarding, but add a clear close (X) that opens the free My Files area, and make the free area useful |
| Default plan | weekly preselected | keep weekly preselected (matches the printer apps seen), test yearly later |
| Yearly framing | "$49.99 per year" | keep the yearly price as the main figure; a per-week equivalent can appear only as smaller secondary text |

**Why these prices.**
- **Lower entry price, not a fix for the gap.** Lowering both prices keeps the gap about the same (86% to 85%). The reason to lower them is that PDF Printer is new (10+ downloads), with few ratings and no free tier to build trust. This is a launch bet, not a proven optimum.
- **Cost of the cut.** If nothing else changes, weekly at $4.99 needs about 40% more weekly payers to earn the same as $6.99, and yearly at $39.99 needs about 25% more payers to earn the same as $49.99. If conversion does not rise by that much, revenue falls.
- **India.** ₹199 a week matches TapScanner (₹199.90) and is above FirstOrder (₹149). ₹2,499 a year is below Adobe (₹2,600) and the printer apps (₹3,450 to ₹5,600), and is about 67% of the US yearly price in rupees. Section 6 explains.
- **Before any regional change,** check the README requirement to confirm regional prices "against the approved Stoic Widgets adjustments". Those approved figures were not reviewed here and may differ from this recommendation.

**Do this in order:**
1. Aaryan records all current prices (US, India, other main markets) in Play Console, for rollback (section 9).
2. Check the Stoic Widgets regional price adjustments.
3. Make the paywall closable and the free area clearer (needs an app update).
4. Change prices on the existing base plans only. Do not create new base plans or rename IDs.
5. With only 10+ downloads, formal A/B tests are not practical yet. Compare before and after, and treat results as directional (section 8).

---

## 2. Market map

| Segment | Apps checked | Typical plan mix | Typical trial | Free tier |
|---|---|---|---|---|
| **PDF editors / office suites** | Adobe Acrobat, WPS Office, Xodo, iLovePDF, Smallpdf, PDF Reader (Simple Design) | monthly + yearly | 3 or 7 days | yes: reading, basic edits, sometimes ads |
| **Scanners** | TapScanner, Genius Scan, CamScanner, Adobe Scan | weekly + yearly (TapScanner), monthly + yearly (Genius Scan) | 3 days weekly, or 1 week | yes, often generous |
| **Printer utilities** (direct competitors) | Smart Printer (KMA, `tech.kma.smart.printer`), Printer App (FirstOrder, `ai.firstorder.printer`) | weekly + yearly | 3 days on weekly (FirstOrder); free-access toggle (KMA) | limited |
| **Ad-supported converters** | Image to PDF (Simple Design) | monthly "remove ads" | none | yes, with ads |

PDF Printer sits in **printer utilities**, with editor features (edit, sign, convert) on top. Its plan mix (weekly + yearly) matches the printer utilities. Its paywall (mostly hard) does not match any segment.

---

## 3. Competitor tables

### 3a. India prices seen on the phone [Phone], 1 Jan 2027

| App | Installs (Play) | Rating (A17 listing) | Plans shown | Trial | Paywall placement and softness |
|---|---|---|---|---|---|
| Adobe Acrobat Reader | 500M+ | 4.5 | ₹2,600/yr (₹216.66/mo, "Save 36%"), ₹340/mo | 7 days, yearly only | after onboarding; X and "Not now"; free tier listed in a Free vs Premium table |
| WPS Office | 500M+ | 4.4 | yearly ₹2,950 or ₹3,050; New Year sale screen: "Try for 3 days at ₹6, then ₹5.40/day" yearly, monthly "₹13.05/day" | 3 days free, or paid trial (₹5 / ₹6) | at launch; X to close; countdown timer; "Buy 12 months, get 6 months free"; "Chosen by 90% of users" |
| TapScanner | 100M+ | 4.5 | ₹3,999/yr ("only ₹76.69 per week", "Save 61%"), ₹199.90/wk | 3 days, weekly | end of onboarding; "Cancel" at top right; weekly preselected; trial toggle "Free Trial Enabled" |
| Image to PDF (Simple Design) | 100M+ | 4.8 | ₹76.96/mo (removes ads) | none | in Settings ("Remove Ads") |
| PDF Reader (Simple Design) | 50M+ | 4.7 | ₹5,200/yr ("Then only ₹14.25/day", "-59%"), ₹1,050/mo ("₹35.0/day") | 3 days, yearly | from an icon only; X to close |
| Xodo | 10M+ | 4.4 | ₹380/yr normally, ₹76 for the first year ("80% OFF", "Offer ends January 8, 2027"), ₹42/mo | 3 days | "Skip for now" on the first screen; Free vs Pro table; free tier adds a watermark |
| iLovePDF | 10M+ | 4.6 | ₹3,050/yr ("34% OFF"), ₹380/mo | 7 days, yearly | in Settings / Premium |
| Genius Scan | 10M+ | 4.7 | ₹4,250/yr, ₹450/mo | 1 week | at launch; "Continue with Genius Scan Basic" is a clear free option; "Genius Scan is free to use" headline |
| Smallpdf | 5M+ | 4.6 | ₹6,000/yr shown as "₹500.00/month, billed as ₹6,000.00/year" ("Save 37%"), ₹800/mo | 7 days | only when a Pro feature is tapped; trial timeline ("Today / Jan 3 reminder / Jan 8 charged") |
| Smart Printer (KMA) | 10M+ | 4.1 | ₹3,450/yr, ₹600/wk | optional, via "Not sure yet? Enable free access" toggle | after onboarding; "Skip" at the bottom |
| Printer App (FirstOrder) | 1M+ | 4.4 | ₹5,600/yr ("only ₹107.40 per week", "28% save"), ₹149/wk | 3 days, weekly, "Enable Free Trial" toggle on | after onboarding; "Skip" at the bottom; full-screen ads |

Not captured on the phone:
- **CamScanner** (500M+ installs): not available on this Play account.
- **Adobe Scan** (100M+): asks for sign-in before showing anything. Its US Play range is $1.99 - $69.99 [Play US].

Notes on sources: the WPS yearly prices ₹2,950 / ₹3,050 and the ₹5 paid trial come from the WPS plan screen captured in the same run, not from the New Year sale screenshot in section 12. The Genius Scan monthly price ₹450 comes from its plan comparison screen. On the WPS sale screen, "then ₹5.40/day" is lower than ₹2,950 a year (about ₹8.08 a day), which fits the "Buy 12 months, get 6 months free" offer spread over 18 months.

Ratings note: the ratings above are what the A17 showed. The public web listings show slightly different ratings for some apps (for example Xodo 4.1, Genius Scan 4.9, KMA 4.0), because Play can show ratings for the device type.

### 3b. US prices

| App | US Play in-app range [Play US] | US App Store in-app purchases listed [iOS US] | Notes |
|---|---|---|---|
| **PDF Printer (ours)** | $6.99 - $49.99 | no iOS listing checked | fits the intended $6.99 weekly and $49.99 yearly [Code] |
| Adobe Acrobat Reader | $0.99 - $299.99 | Acrobat Premium yearly $69.99 (also $48.99), monthly $12.99 / $14.99, weekly $9.99 | Adobe's web plans are $14.99-$24.99/mo billed monthly [Web], a different product line |
| WPS Office | $0.05 - $264.99 | WPS Pro yearly $35.99 (also $17.99, $29.99), WPS Pro AI yearly $35.99, monthly $3.99 / $5.99 | many price points, likely regional or test variants |
| TapScanner | $1.49 - $99.99 | weekly "Unlimited Access" $6.99, "PDF Scanner App Pro" $49.99 (period not stated), monthly $9.99 | if the $49.99 product is yearly, it matches our intended US prices |
| Xodo | $2.99 - $109.99 | Xodo Pro yearly $107.99, monthly $11.99 | web suite $14.99/mo billed yearly [Web] |
| iLovePDF | $5.99 - $46.99 | monthly $5.49, yearly $44.99 | web: $5/mo billed yearly ($60), $9 monthly [Web] |
| Smallpdf | $7.99 - $119.99 | monthly $7.99 / $11.99 / $14.99, yearly $49.99 / $59.99 / $107.99 / $119.99 | wide spread |
| Genius Scan | $0.99 - $49.99 | Ultra $39.99 / $49.99, Plus $11.99 (and $1.99, $4.99) | |
| Adobe Scan | $1.99 - $69.99 | Premium monthly $9.99, yearly $49.99 (also $69.99), Plus yearly $19.99 | |
| CamScanner | $0.49 - $399.99 | 1 year $59.99, 1 month $9.99, 1 week $9.99 (also $49.99, $69.99, $4.99, $6.99) | the $9.99 weekly, $9.99 monthly and $59.99 yearly figures quoted from web sources appear here as listed iOS products |
| Smart Printer (KMA), possibly iOS "Smart Printer App: iPrint" by Rhythmix (same company not confirmed) | $3.99 - $49.99 | weekly $6.99 / $7.99 / $9.99, monthly $14.99 / $19.99, quarterly $49.99, annual $64.99 | |
| Printer App (FirstOrder) | $8.99 - $49.99 | not matched (the iOS app with the same name is by a different developer) | |
| Image to PDF (Simple Design) | $1.99 | iOS "Image to PDF Converter · Edit" by Simple Health (same company as Simple Design not confirmed): weekly $4.99 / $6.99, monthly $4.99 / $9.99, yearly $14.99-$29.99 | Android sells a single $1.99 product |
| PDF Reader (Simple Design) | $9.99 - $49.99 | not checked | |

**What the US data supports.** For printer and scanner apps, US yearly prices cluster around **$40-$70**, and US weekly prices around **$5-$10**. Our $49.99 yearly is inside that cluster. Our $6.99 weekly is also inside it. So our US prices are not out of line one by one. The concerns are the ratio between them, and the hard paywall.

**Weak spots in the US data.** We did not see competitor paywalls on a US Android account. The App Store shows a list of in-app purchases, which can include older prices and variants, and it does not say which one is offered today. Treat the US competitor numbers as a range, not exact current prices.

### 3c. India vs US price level (rough)

Exchange rate used: 1 USD = ₹93.63 (open.er-api.com, updated 1 Jan 2027 05:32 IST).

| App | India yearly [Phone] | US yearly reference | India as % of US (in USD terms) |
|---|---|---|---|
| Xodo | ₹380 regular (≈ $4.06) | $107.99 [iOS US] | ≈ 4% |
| Adobe Acrobat | ₹2,600 (≈ $27.8) | $69.99 [iOS US] | ≈ 40% |
| iLovePDF | ₹3,050 (≈ $32.6) | $44.99 [iOS US] | ≈ 72% |
| Smart Printer (KMA) | ₹3,450 (≈ $36.85) | $49.99, top of Play US range | ≈ 74% (proxy) |
| TapScanner | ₹3,999 (≈ $42.7) | $49.99 [iOS US], period not stated | ≈ 85% |
| Genius Scan | ₹4,250 (≈ $45.39) | $49.99, top of Play US range | ≈ 91% (proxy) |
| PDF Reader (Simple Design) | ₹5,200 (≈ $55.54) | $49.99, top of Play US range | ≈ 111% (proxy) |
| Printer App (FirstOrder) | ₹5,600 (≈ $59.81) | $49.99, top of Play US range | ≈ 120% (proxy) |

Competitors price India anywhere from a small fraction of their US price (Xodo) to more than their US price (PDF Reader, FirstOrder, if the top of the Play range is their yearly price). Rows marked "proxy" use the top of the US Play range, which may not be the yearly plan. There is no single rule, and the direct printer competitors did not price India far below the US. This is why section 6 treats the India price as a choice to test.

---

## 4. Patterns

### Plan mix
- **Printer utilities and TapScanner:** weekly + yearly. Weekly is preselected on TapScanner, KMA and FirstOrder.
- **Editors and scanners from bigger companies:** monthly + yearly (Adobe, Xodo, iLovePDF, Smallpdf, Genius Scan, PDF Reader).
- RevenueCat's State of Subscription Apps 2025 reports that weekly plans dominate in some categories and yearly in others, and that weekly plan retention "rarely exceeds 10% at six months" [Web]. Weekly earns fast but churns fast.

### Trials
- 3-day trials: TapScanner and FirstOrder (weekly plans), PDF Reader (yearly), Xodo.
- 7-day trials: Adobe (yearly), iLovePDF (yearly), Smallpdf (shown with monthly selected), Genius Scan ("1 week", yearly).
- Trial toggles ("Enable Free Trial", "Not sure yet? Enable free access") appear on TapScanner, KMA and FirstOrder. The toggle lets the user choose whether to start with a trial.

### Paywall timing and softness
- Timing: after onboarding (Adobe, KMA, FirstOrder, ours), at launch (WPS, Genius Scan), at the end of onboarding (TapScanner), or only when a paid feature is tapped (Smallpdf) or from an icon (PDF Reader, Image to PDF).
- Softness: every competitor paywall seen could be closed or skipped (X, "Not now", "Skip", "Cancel", "Continue with ... Basic").
- RevenueCat 2025 reports that hard paywall apps convert downloads to paid users faster, but also have higher refund rates (5.8% vs 3.4% for freemium) and risk churn if users feel locked in too early [Web].

### Free tier
- Editors and scanners keep core use free: reading, scanning, basic edits. Paid tiers remove limits, watermarks or ads, or unlock editing, OCR and conversion.
- Genius Scan says "Genius Scan is free to use" on its paywall and offers "Continue with Genius Scan Basic".
- Our free area is only saved files that already exist. A new user who has not paid has nothing saved, so the free area is empty for them.

### Pricing psychology and tactics seen
- **Per-week or per-day framing** of longer plans: TapScanner "only ₹76.69 per week", FirstOrder "only ₹107.40 per week", PDF Reader "₹14.25/day", WPS "₹5.40/day", Smallpdf "₹500.00/month" for a yearly plan.
- **Save badges:** Adobe 36%, iLovePDF 34%, Smallpdf 37%, PDF Reader 59%, TapScanner 61%, FirstOrder 28%.
- **Trial timelines:** Smallpdf shows "Today / reminder / charged on" dates.
- **Sales and urgency:** WPS countdown "Offer ends in 00:09:08", WPS "Buy 12 months, get 6 months free", Xodo "Limited Time Offer - 80% OFF ... ends January 8, 2027".
- **Social proof:** star ratings, user counts ("Trusted by 50 Million+ users"), testimonials, "Chosen by 90% of users" (WPS).
- **Paid trials:** WPS "Try for 3 days at ₹6".

Some of these tactics are risky under Play policy (section 10). Do not copy countdowns, "chosen by 90%" claims we cannot back up, or per-day framing that hides the real charge.

---

## 5. Where PDF Printer stands today

From the code at `bcd6fdb` (PR #1 head) and the Play listing:

| Item | Finding | Source |
|---|---|---|
| Product | one subscription `pdf_printer_premium`, entitlement `premium`, via RevenueCat (`default` offering) | [Code] Subscriptions.kt |
| Weekly | base plan `weekly`, trial offer `three-day-trial` (P3D). Debug preview shows "$6.99" | [Code] |
| Yearly | base plan `yearly`, no trial. Debug preview shows "$49.99" | [Code] |
| US prices | README: "Set the U.S. base prices in Play Console to $6.99/week and $49.99/year." Listing range $6.99 - $49.99 | [Code], [Play US] |
| India prices | **not seen**. The installed copy on the A17 (version 1.0.0, updated 26 Dec 2026, not installed from Google Play) opened straight to Home, so the paywall did not show. At this revision Home only shows with Premium access, so that copy may have had access or been a different build | phone run, [Code] |
| Default selection | weekly preselected | [Code] OfferScreen.kt |
| Button | "START 3-DAY FREE TRIAL" when the selected plan has a trial, else "SUBSCRIBE YEARLY" / "SUBSCRIBE WEEKLY" | [Code] |
| Terms line | "3 days free, then $X per week. Auto-renews. Cancel in Google Play." or "$X per year starting today. Auto-renews. Cancel in Google Play." | [Code] |
| Placement | onboarding first, then the paywall | [Code] Workspace.kt |
| Way out | "Open My Files" text link, plus Restore purchases (for existing subscribers). There is also a hidden reviewer-code route for Google's reviewers | [Code] |
| Free area | saved files can be read, shared, saved and managed (search, folders, favourites). Print, edit, mark up, fill and sign, convert and import are hidden. The card says "The tools need a plan. Files you saved earlier stay here." | [Code] FilesScreen.kt, DocumentScreens.kt |
| Waiting work | a file opened or shared before subscribing waits up to 24 hours and opens once a plan starts | README |
| Listing | "A subscription is required to use the printing, scanning and editing tools." "Eligible new weekly subscribers can try the app for three days." "You can still access files you saved earlier if your plan ends." | [Play US] listing, updated Dec 31, 2026 |
| Analytics | PostHog events `pdf_printer_paywall_viewed`, `pdf_printer_button_clicked` (paywall buttons), onboarding steps | [Code] Analytics.kt |

**Strengths**
- Plan mix matches the printer apps seen.
- Terms text is clear about price, renewal and cancelling.
- Prices come from Google Play, so they show in local currency.
- Manage subscription link exists.

**Weaknesses**
- Mostly hard paywall, unlike every competitor checked.
- The way out is a small text link, easy to miss.
- The free area is empty for new users, so closing the paywall gives little value.
- The 86% gap between weekly and yearly.
- No trial on yearly. That is fine, but it is a test option.
- No per-week framing or savings badge on yearly, which TapScanner and FirstOrder use to sell yearly.

---

## 6. Recommended pricing structure

### 6a. Options for the US

| Option | Weekly | Yearly | Yearly saving vs paying weekly for a year | Comment |
|---|---|---|---|---|
| A. Keep as is | $6.99 | $49.99 | 86% | current |
| B. Lower weekly only | $4.99 | $49.99 | 81% | smaller gap |
| **C. Lower both (recommended)** | **$4.99** | **$39.99** | **85%** | lower entry price on both plans; gap stays large |
| D. Lower weekly more | $3.99 | $39.99 | 81% | smaller gap, less weekly revenue |
| E. Raise yearly | $6.99 | $69.99 | 81% | not advised for a new app with few ratings |

Honest note: with a weekly plan, the yearly saving is naturally large. TapScanner India: ₹199.90 × 52 = ₹10,394.80 vs ₹3,999, a 61% saving. FirstOrder: ₹149 × 52 = ₹7,748 vs ₹5,600, a 28% saving. To get near 60%, weekly would need to be about $1.90 if yearly is $39.99, which is too low to be worth it. Option C is recommended as a **lower entry price**, not because it narrows the gap. If narrowing the gap matters more, B or D do that better (81%), at the cost of weekly revenue (D) or a higher yearly price (B).

Break-even: weekly at $4.99 needs about 40% more weekly payers than $6.99 to earn the same; yearly at $39.99 needs about 25% more yearly payers than $49.99.

Yearly at $39.99 is about $0.77 a week. At $49.99 it is about $0.96 a week.

### 6b. India

Recommended starting point: **weekly ₹199, yearly ₹2,499**. More aggressive launch option: **₹199 weekly, ₹1,499 yearly**.

Why:
- ₹199 a week is about the same as TapScanner (₹199.90), above FirstOrder (₹149) and well below KMA (₹600) [Phone].
- ₹2,499 a year is just under Adobe (₹2,600) and below the printer apps (KMA ₹3,450, FirstOrder ₹5,600). At ₹93.63 per USD, $39.99 is about ₹3,744, so ₹2,499 is about 67% of the US price. That is within the wide spread seen in section 3c.
- ₹1,499 would be about 40% of the US price, like Adobe's ratio, but well below the direct printer competitors. Choose it only as a deliberate low-price bet on conversion.
- Xodo is the cheapest editor seen: ₹380 a year normally, ₹76 for the first year in a sale.
- India gap: ₹199 × 52 = ₹10,348, so ₹2,499 a year is 76% cheaper than paying weekly for a year, and ₹1,499 is 86% cheaper.

Before changing India or any regional price, check the README note: "confirm all regional prices against the approved Stoic Widgets adjustments."

### 6c. Other markets (suggested, weaker evidence)

We have no competitor paywall data for these markets. The suggestions below are rough purchasing-power judgements. **Treat them as starting points and check them in Play Console.** Google Play converts a price into local currency, adds tax where prices include tax, and rounds to local conventions [Web: Play Console Help, Create and manage subscriptions]. Converted prices are fine as a default; custom prices are worth setting where there is evidence competitors price lower.

| Market | Weekly | Yearly | Basis |
|---|---|---|---|
| United States | $4.99 | $39.99 | recommendation |
| India | ₹199 | ₹2,499 | competitor India prices [Phone] |
| Eurozone | €4.99 | €39.99 | same number as USD, common practice; not verified against competitors |
| United Kingdom | £4.49 | £34.99 | slightly below the USD number; not verified |
| Brazil | R$14.90 | R$119.90 | lower price level; not verified |
| Mexico | MX$59 | MX$499 | lower price level; not verified |
| Indonesia | Rp 39,000 | Rp 299,000 | lower price level; not verified |
| Canada / Australia | CAD 6.99 / AUD 7.99 | CAD 54.99 / AUD 59.99 | similar to US; not verified |

Exchange rates on 1 Jan 2027 for reference: EUR 0.946, GBP 0.788, BRL 5.72, MXN 20.02, IDR 18,497, CAD 1.444, AUD 1.543 per USD (open.er-api.com).

### 6d. Regional pricing on Google Play
- Each base plan has a price per country/region. You can set one price for many countries at once ("Update prices" > "Set price"), and Play converts it, adds tax where needed and rounds it. Or you can edit one country with the pencil icon [Web].
- Automatic conversion follows exchange rates, not local purchasing power. For India, set a custom price.
- When you change a price, existing subscribers keep their old price by default (they go into a legacy price cohort). Moving them to a new price is a separate choice [Web: Android Developers, Change subscription prices]. After a price **cut**, this means existing subscribers keep paying the old, higher price unless they are moved. Decide this with Sameer.

### 6e. Play subscription features that matter here
- **Base plans:** one subscription can have several base plans, for example weekly auto-renewing and yearly auto-renewing. Billing periods include weekly, every 4 weeks, monthly and yearly [Web].
- **Offers:** a base plan can have offers, such as a free trial or an introductory price, with eligibility rules. "New customer acquisition" can mean "never had any subscription in this app" [Web]. Our weekly trial offer is `three-day-trial`.
- **Prepaid plans:** prepaid plans do not renew automatically. Periods include 1 week. Not recommended now; auto-renewing is the norm in this category.
- **Trials:** the trial is an offer on the base plan. Google Play decides eligibility and shows it before checkout. The app shows the trial only for the weekly plan, and only if Play returns the offer `three-day-trial` with a 3-day free phase. The button text is fixed as "START 3-DAY FREE TRIAL" [Code]. A trial on yearly, or a trial of a different length, would not show without an app change.

---

## 7. Paywall and UX recommendations

1. **Make the paywall closable.** Add a visible X in a top corner that opens My Files (the free area). Keep "Open My Files" as well if you like. Every competitor checked lets people close the paywall. Play policy lists a missing or hard-to-see dismiss button as a violation example when users can access content without subscribing [Web]. Our free area exists, so the way out should be obvious.
2. **Make the free area worth opening.** Options, from least to most work:
   - Let free users open and view any PDF or photo they pick, and share it.
   - Allow a small free allowance, for example 1 print or scan per day, then show the paywall. This needs product work and a clear counter.
   - Keep printing, editing, signing and converting paid.
   Decide this with Sameer. It changes the product, not just the price.
3. **Keep the paywall after onboarding.** Competitors do the same. Showing it after the user has seen what the app does is fine.
4. **Show the real charge first.** Keep "$39.99 per year" as the main yearly figure. A per-week equivalent ("about $0.77 a week") can appear as smaller secondary text. A "Save 85%" badge would highlight the large gap, so leave it out unless the gap is narrowed. Play policy lists "annual subscriptions that most prominently display their pricing in terms of monthly cost" as a violation example [Web]. Smallpdf shows its yearly plan as a monthly figure first; do not copy that.
5. **Trial toggle (optional test).** FirstOrder and TapScanner use a trial toggle. It can raise trial starts, but it adds a step. Test it later; do not add it in the first change.
6. **Trial clarity.** Keep the current line "3 days free, then $X per week. Auto-renews. Cancel in Google Play." Consider a Smallpdf-style timeline (Today / reminder / charged) as a test.
7. **Default plan.** Keep weekly preselected, as the printer apps seen do. Test yearly preselected.
8. **No countdowns or fake urgency.**

---

## 8. What to A/B test

The app has 10+ downloads, so formal A/B tests are not practical yet. Detecting a 5% change in revenue per install needs far more users than that (often tens of thousands per variant, depending on conversion). Until traffic grows, make one change at a time, compare the weeks before and after, and call the results directional.

Primary metric: **revenue per install after 35 days** (trials that convert, minus refunds). Secondary: trial start rate, trial-to-paid rate, refund rate, paywall close rate, uninstall within 1 day, rating.

| # | Test | A | B | Needs | Success threshold (once traffic allows) |
|---|---|---|---|---|---|
| 1 | Paywall softness | current (small "Open My Files" link) | visible X to free area | app update and a way to split users | B wins if revenue per install is not lower by more than 5%, and refund rate or 1-star reviews fall |
| 2 | Weekly price | $6.99 | $4.99 | Play Console price change or price experiment | B wins if revenue per install is at least 5% higher |
| 3 | Yearly price | $49.99 | $39.99 | Play Console | same |
| 4 | India price | current India price | ₹199 / ₹2,499 | Play Console | same |
| 5 | Default plan | weekly preselected | yearly preselected | app update and a way to split users | B wins if revenue per install is higher and refunds do not rise |
| 6 | Yearly trial | no trial | 7-day trial on yearly | Play Console offer **and** an app change: the code only recognises the weekly `three-day-trial` offer | B wins if revenue per install is higher |
| 7 | Trial toggle | none | "Enable free trial" toggle | app update and a way to split users | B wins if trial starts rise without lower trial-to-paid |

If prices are changed now, tests 2 to 4 become before/after comparisons against the old prices, not side-by-side tests.

Measurement: PostHog already records `pdf_printer_paywall_viewed` and paywall button taps, including plan selection, "Open My Files" and restore [Code]. Missing: trial started, purchase completed, purchase cancelled, and refunds. PostHog events turn off GeoIP (`$geoip_disable`), so use Play Console or RevenueCat for revenue and conversion by country.

## 9. Play Console steps for Aaryan

1. Open Play Console, choose **Smart Printer: Print Scan PDF** (`com.widgetpreneur.pdfprinter`).
2. Go to **Monetize with Play > Products > Subscriptions** and open **pdf_printer_premium**.
3. Under **Base plans and offers**, open **weekly** and **yearly**. Write down (or export) the current price for **every country**, including the **United States** and **India**. Keep this list for rollback. Send it to Sameer before changing anything.
4. Check the weekly offer **three-day-trial**: it should be active, a 3-day free trial, eligibility new customers, and available in India and the other main countries. Leave its ID and length as they are.
5. Check the README note about the "approved Stoic Widgets adjustments" for regional prices, and compare them with the suggestions here.
6. Agree the new prices with Sameer. Suggested: US weekly $4.99, US yearly $39.99, India weekly ₹199, India yearly ₹2,499 (or ₹1,499 as the aggressive option).
7. **Edit prices on the existing base plans only.** The app only accepts the subscription `pdf_printer_premium` with base plans `weekly` and `yearly`, and the trial offer `three-day-trial` [Code]. Do not create replacement base plans, rename IDs, or change the trial length, or the plans or trial may stop showing and purchases may not unlock Premium.
8. To change a price: open the base plan, click the pencil in the Price column for the country, enter the new price, **Save**. For several countries, use **Update prices**, select countries, **Set price**.
9. Existing subscribers keep their old price by default. After a price cut, decide with Sameer whether to move them to the new, lower price.
10. If the India price is currently an automatic conversion of the US price, replace it with the custom India price.
11. The paywall changes (visible close button, free area) need an app update. Prices shown in the app come from Google Play, so price changes do not need an app update. The debug preview prices in `OfferScreen.kt` (`ExamplePrices`) are only for debug builds; update them to match if prices change.
12. Check the changes are live: open the paywall on a phone with a US account and one with an India account, and confirm the prices and the 3-day trial show.
13. Test with a license tester on the internal track: weekly trial starts, yearly purchase, restore, and closing the paywall.
14. Check the store listing text still matches: it says a subscription is required for the tools, and eligible new weekly subscribers can try the app for three days.

## 10. Risks and policy notes

- **Clear terms.** Play's Subscriptions policy requires clear disclosure of price, billing frequency, auto-renewal, whether a subscription is required, and trial terms. Users should not need an extra action to see them [Web]. Our terms line does this today; keep it when changing the layout.
- **Dismiss button.** A missing or unclear dismiss button is a listed violation example when content is available without subscribing [Web]. Our "Open My Files" link works, but it is small.
- **Per-period framing.** Showing an annual price mainly as a monthly cost is a listed violation example [Web]. Keep the billed amount most prominent.
- **Misleading urgency.** Countdown timers that reset, or "limited time" claims that are not true, can be deceptive. Avoid them.
- **Unproven claims.** "Chosen by 90% of users" or user counts must be true. Do not add them without data.
- **Hard paywall and refunds.** RevenueCat's State of Subscription Apps 2025 reports higher refund rates for hard paywall apps (5.8% vs 3.4%) [Web]. This is a correlation across apps, not proof that a hard paywall causes refunds. A newer edition may exist; it was not checked.
- **Price gap.** A weekly price far above the yearly equivalent might lead to complaints about value. This is a hypothesis; we have no data on it.
- **Service fee and tax.** Google Play's fee for auto-renewing subscriptions is 15% in the markets listed on its service fee page [Web]. Net revenue is lower than the listed price, and lower again where the displayed price includes tax.

---

## 11. Caveats and unknowns

- Competitor paywalls were seen only on an India Play account. US competitor plan prices come from listing ranges and iOS in-app purchase lists, which can include old prices.
- Our own India price was not seen on the phone. Aaryan should check Play Console.
- PDF Printer has 10+ downloads, so there is no conversion or revenue data yet. All recommendations are starting points to test.
- CamScanner and Adobe Scan paywalls were not seen on Android.
- Regional prices outside the US and India are unverified suggestions.
- The "approved Stoic Widgets adjustments" mentioned in the README were not reviewed here. They may conflict with the regional suggestions.
- The code checked is PR #1 head `bcd6fdb`, which may differ from the live Play build. The live prices per plan were not confirmed in Play Console.
- Our own paywall was not seen on the phone.
- The free allowance idea changes product behaviour and needs Sameer's decision.

---

## 12. Screenshots (Galaxy A17, India account, 1 Jan 2027)

| Adobe Acrobat: Free vs Premium, yearly ₹2,600 with 7-day trial | WPS Office: New Year sale, countdown, daily framing |
|---|---|
| ![Adobe Acrobat paywall](pricing/screens/01-adobe-acrobat.png) | ![WPS Office paywall](pricing/screens/02-wps-office-new-year-sale.png) |

| TapScanner: weekly preselected, trial toggle, yearly per week | Xodo: 80% first-year offer with end date |
|---|---|
| ![TapScanner paywall](pricing/screens/03-tapscanner.png) | ![Xodo paywall](pricing/screens/04-xodo.png) |

| iLovePDF: yearly ₹3,050, monthly ₹380, 7-day trial | Smallpdf: trial timeline (monthly selected, ₹800 charge shown), yearly shown per month |
|---|---|
| ![iLovePDF paywall](pricing/screens/05-ilovepdf.png) | ![Smallpdf paywall](pricing/screens/06-smallpdf.png) |

| Genius Scan: "free to use", clear free option | PDF Reader (Simple Design): yearly ₹5,200, per-day framing |
|---|---|
| ![Genius Scan paywall](pricing/screens/07-genius-scan.png) | ![PDF Reader paywall](pricing/screens/08-pdf-reader-simple-design.png) |

| Smart Printer (KMA): weekly ₹600, yearly ₹3,450, "Enable free access" toggle (off), Skip | Printer App (FirstOrder): weekly ₹149 with 3-day trial, yearly ₹5,600, Skip |
|---|---|
| ![Smart Printer KMA paywall](pricing/screens/09-smart-printer-kma.png) | ![Printer App FirstOrder paywall](pricing/screens/10-printer-app-firstorder.png) |

---

## Sources

- Phone research, Galaxy A17, 1 Jan 2027: paywall screenshots and UI dumps for the apps above (India Play account).
- Google Play listings, US store, fetched 1 Jan 2027, for example https://play.google.com/store/apps/details?id=com.widgetpreneur.pdfprinter&hl=en_US&gl=US and the same pattern for each competitor package.
- US App Store pages, fetched 1 Jan 2027: Acrobat Reader id469337564, Adobe Scan id1199564834, CamScanner id388627783, Genius Scan id377672876, iLovePDF id1207332399, Smallpdf id1485259500, TapScanner id1382564905, WPS Office id1491101673, Xodo id805075929, Smart Printer App: iPrint id6445919810, Image to PDF Converter · Edit id1597239701.
- Adobe Acrobat plans: https://www.adobe.com/acrobat/pricing/business.html
- Xodo pricing: https://xodo.com/pricing
- iLovePDF pricing: https://www.ilovepdf.com/pricing
- Google Play Console Help, Understanding subscriptions: https://support.google.com/googleplay/android-developer/answer/12154973
- Google Play Console Help, Create and manage subscriptions: https://support.google.com/googleplay/android-developer/answer/140504
- Google Play Subscriptions policy: https://support.google.com/googleplay/android-developer/answer/9900533
- Google Play service fees: https://support.google.com/googleplay/android-developer/answer/112622
- Change subscription prices: https://developer.android.com/google/play/billing/price-changes
- RevenueCat, State of Subscription Apps 2025: https://www.revenuecat.com/state-of-subscription-apps-2025/
- Exchange rates: https://open.er-api.com/v6/latest/USD (updated 1 Jan 2027 00:02 UTC)
- This repo: `app/src/main/java/com/widgetpreneur/pdfprinter/OfferScreen.kt`, `Subscriptions.kt`, `Workspace.kt`, `WorkspaceModel.kt`, `FilesScreen.kt`, `DocumentScreens.kt`, `Analytics.kt`, `README.md` at `bcd6fdb`.
