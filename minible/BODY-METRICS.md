# Body metrics from weight, height, age and sex

Purpose: what a household weight display can sensibly derive from weight, height, age and sex, with formulas, cutoffs, valid ranges, accuracy, and how to present it responsibly.
Coefficients are the widely published ones; unit tests against worked examples from the papers are recommended, and exact cutoffs should be checked against the linked source before showing clinical-looking text.

Notation: w = weight kg, h = height cm, H = height m (h/100), a = age years, s = sex.

## 1. BMI (adults, 18+; WHO uses 20+ for adult tables, 19 and under use growth references)

Formula: BMI = w / H^2 (kg/m^2).

WHO adult categories (WHO 1995/2000/2004; ICD-based):
- < 16.0 severe thinness (grade III underweight)
- 16.0 - 16.99 moderate thinness (grade II)
- 17.0 - 18.49 mild thinness (grade I)
- 18.5 - 24.99 normal ("healthy") range
- 25.0 - 29.99 overweight (pre-obese)
- 30.0 - 34.99 obesity class I
- 35.0 - 39.99 obesity class II
- >= 40.0 obesity class III

Many apps write the normal upper edge as 24.9; use "< 25" to avoid a gap at 24.95.

Distance to healthy range (kg):
- w_low = 18.5 * H^2, w_high = 25.0 * H^2 (25.0 as exclusive upper edge; the "24.9" variant differs by about 0.3 kg).
- If w < w_low: "w_low - w kg below". If w > w_high: "w - w_high kg above". Otherwise inside; show both margins.
- Example h = 175: H^2 = 3.0625, range 56.7 - 76.6 kg.

Limits:
- Does not distinguish fat from lean mass: muscular people are overestimated; low muscle mass (sarcopenic obesity, elderly) is underestimated. Does not show fat distribution (waist-to-height ratio below 0.5 is a useful add-on if waist is known; NICE NG246 2025 recommends using it with BMI).
- Sex: at equal BMI women have higher body fat % than men. Age: body fat rises with age at equal BMI; height shrinks in old age (inflates BMI).
- Ethnicity: WHO expert consultation 2004 (Lancet 363:157): for Asian populations, public-health action points 23.0 (increased risk, 23.0 - 27.4) and 27.5 (high risk); 18.5 - 22.9 acceptable. NICE PH46 also uses 23 / 27.5 for South Asian, Chinese, other Asian, Middle Eastern, Black African and African-Caribbean adults as risk triggers. WHO stresses these are action points, not reclassification; keep 18.5 as the lower bound. Some countries use their own cutoffs (Japan: obesity >= 25; China WGOC: overweight 24, obesity 28).
- Critiques: AMA policy 2023 (BMI is a screening tool, not diagnostic); Lancet Diabetes Endocrinol Commission 2025 on clinical obesity (BMI alone is insufficient). Use BMI as screening only.

Older adults (65+):
- Official WHO/NICE tables are not age-adjusted for adults. Evidence: Winter et al., Am J Clin Nutr 2014 meta-analysis (32 cohorts): lowest mortality at BMI about 24 - 30 for 65+; Flicker 2010 (JAGS): lowest mortality 23 - 30 in 70+. Some geriatric sources: acceptable 22 - 27 (some say 24 - 29). ESPEN GLIM 2019 low-BMI criterion: < 20 if under 70, < 22 if 70 or older (Asia: < 18.5 / < 20). MUST (BAPEN): BMI < 20 scores 1, < 18.5 scores 2.
- Recommendation: from 65, widen the "OK" band downward (treat 18.5 - 22 as "low-normal, watch", not as praise) and do not tell older users to lose weight just for 25 - 29.9. Show a soft note: "older adults: slightly higher BMI is often fine; talk to a doctor".

## 2. Children and teens (2-19)

- Adult cutoffs do not apply: BMI changes strongly with age (rises in infancy, minimum at about age 5-6 "adiposity rebound", then rises) and differs by sex, so BMI is compared to a reference distribution for exact age and sex.
- CDC 2000 growth charts (ages 2 - 19.99): percentiles by sex and age in months. < 5th underweight; 5th to < 85th healthy weight; 85th to < 95th overweight; >= 95th obesity. Severe obesity: >= 120% of the 95th percentile, or BMI >= 35 (whichever is lower); class 2: 120 to < 140% / BMI 35 to < 40; class 3: >= 140% / BMI >= 40 (CDC extended charts, Wei et al. 2022 / Hales 2018).
- WHO 2007 growth reference (5 - 19 years), BMI-for-age z-scores: < -3 severe thinness; < -2 thinness; -2 to +1 normal; > +1 overweight (about BMI 25 at 19); > +2 obesity (about BMI 30 at 19). Under 5: WHO Child Growth Standards 2006 (weight-for-length/height z-scores; > +1 risk of overweight, > +2 overweight, > +3 obesity; wasting < -2). WHO: do not use BMI percentiles below age 2 (use weight-for-length).
- Needed data: sex, exact age in months (CDC table index 24.0 - 240.5 months, mid-month), weight, height (stature, not length, from age 2).
- Implementation: LMS method. z = ((BMI/M)^L - 1) / (L*S), or z = ln(BMI/M)/S if L = 0; percentile = Phi(z) (normal CDF). CDC publishes LMS tables (bmiagerev.csv, "Data Table of BMI-for-age Charts"); US Government work, public domain. WHO publishes z-score tables (bfa-boys/girls-z-5-19) freely; use with attribution (check WHO terms). Both are small (about 200 rows per sex) and easy to embed. CDC interpolates by age in months and linearly between rows; WHO uses month tables 61 - 228 months.
- Recommendation: for under 20 show only a percentile/z category with soft wording, or "ask your pediatrician"; never give a kg target. Parents decide. Default off for children.

## 3. "Ideal weight" formulas

Height in inches over 60 (5 ft): X = (h/2.54) - 60. Results in kg. Devine, Robinson, Miller and Hamwi are valid only for height >= 152 cm (5 ft); below that they extrapolate.
- Devine (1974, Drug Intell Clin Pharm; designed for drug dosing): male 50.0 + 2.3 X; female 45.5 + 2.3 X.
- Robinson (1983, Drug Intell Clin Pharm): male 52.0 + 1.9 X; female 49.0 + 1.7 X.
- Miller (1983, Drug Intell Clin Pharm): male 56.2 + 1.41 X; female 53.1 + 1.36 X.
- Hamwi (1964, ADA diabetic diets): male 48.0 + 2.7 X; female 45.5 + 2.2 X (original in lb: 106 + 6 per inch male; 100 + 5 female).
- Broca (1871): male h - 100; female h - 105 (variants: x0.9 / x0.85 "Broca index"). Fits only about 155 - 175 cm.
- Lorentz: male h - 100 - (h - 150)/4; female h - 100 - (h - 150)/2.
- Peterson 2016 (Am J Clin Nutr 103:1197): IBW = 2.2 * BMI_target + 3.5 * BMI_target * (H - 1.5), with BMI_target = 22 for "ideal"; works for any chosen BMI (so also for the 18.5 and 25 bounds) and any height, sex-independent. Derived to reconcile older formulas with BMI.
- Differences: for a male of 175 cm (X = 8.9 in): Devine 70.5, Robinson 68.9, Miller 68.8, Hamwi 72.0, Broca 75, Lorentz 68.8, BMI 22 = 67.4. Spread about 5 kg at 175 cm, widening to 10+ kg for tall and short people.
- None is endorsed by WHO/CDC/NIH for health assessment; Devine/Robinson/Miller are pharmacologic dosing conventions; health agencies use BMI ranges.
- Recommendation: do not show "ideal weight"; show a healthy weight range (BMI 18.5 - 25 weights), optionally BMI 22 (= Peterson) as a midpoint reference.

## 4. Derived estimates

BMR (kcal/day), adults:
- Mifflin-St Jeor (1990, Am J Clin Nutr 51:241): 10 w + 6.25 h - 5 a + 5 (male); 10 w + 6.25 h - 5 a - 161 (female). Derived on ages 19 - 78, including obese. ADA evidence review (Frankenfield 2005): most accurate predictive equation, within 10% of measured in about 82% of non-obese and 70% of obese people; individual errors up to +/- 20%.
- Harris-Benedict revised (Roza and Shizgal 1984): male 88.362 + 13.397 w + 4.799 h - 5.677 a; female 447.593 + 9.247 w + 3.098 h - 4.330 a. Tends to overestimate by 5 - 15% in modern populations.
- Katch-McArdle: 370 + 21.6 * LBM (kg); needs measured body fat (BIA/DXA); no sex term; only as good as the LBM input.
- Under 18: use Schofield or FAO/WHO/UNU 2004 equations (age bands); skip for minors.
- TDEE = BMR * PAL: sedentary 1.2; lightly active 1.375; moderately 1.55; very active 1.725; extra active 1.9 (FAO/WHO PAL ranges 1.40 - 2.40, typical sedentary 1.4 - 1.69). Users systematically misjudge activity; overall error +/- 15 - 25%. Present as a range, never as a prescription. Do not suggest intake below about 1200 kcal (women) / 1500 kcal (men) without supervision.
- "7700 kcal = 1 kg" is an approximation only (Hall 2011 Lancet: dynamic model; change slows as you lose); do not promise forecasts.

Body fat % estimated from BMI (adults; population-level, individual error 4 - 7 percentage points):
- Deurenberg 1991 (Br J Nutr 65:105): BF% = 1.20 BMI + 0.23 a - 10.8 s - 5.4, s = 1 male, 0 female. SEE about 4 - 5%. Children: BF% = 1.51 BMI - 0.70 a - 3.6 s + 1.4. Biased in the elderly and at extremes.
- Gallagher 2000 (Am J Clin Nutr 72:694): BF% = 64.5 - 848/BMI + 0.079 a - 16.4 s + 0.05 s a + 39.0 s/BMI, s = 1 male, 0 female (white adults; ethnicity- and age-specific variants exist). SEE about 4 - 7%.
- CUN-BAE (Gomez-Ambrosi 2012, Obesity 20 (to be verified)): BF% = -44.988 + 0.503 a + 10.689 s + 3.172 BMI - 0.026 BMI^2 + 0.181 BMI s - 0.020 BMI a - 0.005 BMI^2 s + 0.00021 BMI^2 a, s = 0 male, 1 female. Validated against air-displacement plethysmography, adults 18 - 80, r about 0.89; still +/- 4 - 6 points individually.
- Summary: only population-level estimates. If shown, label "estimate", round to whole % and show a range (for example +/- 5), or omit. Typical healthy ranges (ACE/ACSM style, not WHO): men 10 - 20% (young) to 13 - 25% (older), women 18 - 28% to 22 - 33%; there are no WHO cutoffs.

Lean body mass (kg), h in cm:
- Boer 1984: male 0.407 w + 0.267 h - 19.2; female 0.252 w + 0.473 h - 48.3.
- James 1976: male 1.10 w - 128 (w/h)^2; female 1.07 w - 148 (w/h)^2 (underestimates in obesity; curves downward above about w/h 0.5).
- Hume 1966: male 0.32810 w + 0.33929 h - 29.5336; female 0.29569 w + 0.41813 h - 43.2933.
- Accuracy: designed for drug dosing; within about +/- 3 - 4 kg (5 - 10%) of DXA in non-extreme cases; Boer/Hume preferred in obesity (James is non-monotonic). Same family of limitation as BMI-derived fat.

Body surface area (m^2):
- Mosteller 1987 (NEJM 317:1098): sqrt(h * w / 3600).
- DuBois and DuBois 1916: 0.007184 * w^0.425 * h^0.725.
- The two agree within 1 - 2% for adults; used for dosing. Of little value to a household user: omit.

## 5. What BIA scales add

- Principle: a small AC current (50 kHz or multi-frequency) between electrodes (feet only, or hands plus feet); impedance relates to total body water; fat-free mass is estimated from impedance, height, weight, age and sex via proprietary regression equations; fat = weight - FFM.
- Adds an individual measurement instead of a population average, so it can respond to muscle gain versus fat loss; useful for trends in the same person on the same device.
- Accuracy: validation reviews (Kyle 2004; Achamrah 2018; Ward 2019; consumer scale studies): in healthy adults at best +/- 3 - 5 percentage points of body fat versus DXA/4-compartment; foot-to-foot consumer devices bias +/- 5 - 8, with systematic over/underestimation at extremes (underestimate in obesity, overestimate in lean people and athletes). Between-device differences of several points: the absolute value is unreliable, the trend over weeks somewhat better but still confounded.
- Confounders: hydration (dehydration inflates the fat estimate; alcohol, sodium), recent meal, exercise, sweat, menstrual cycle, skin temperature, foot dryness, time of day. Standardize: morning, same state, same scale.
- Safety: not for pacemakers, ICDs or other implanted devices; manufacturers advise against use in pregnancy. Edema, dialysis and heart failure disturb it.
- Recommendation: if the scale supplies BIA numbers, import them as "device estimate", show trends only, never mix with formula-derived values on the same axis. Weight is the reliable signal.

## 6. Weight trends

- Day-to-day fluctuation: typically +/- 0.5 - 1 kg (up to about 2 kg) from water, sodium, glycogen (about 3 g water per g glycogen), gut contents, menstrual cycle. Weight is usually lowest in the morning after voiding and before eating, and 0.5 - 1 kg higher in the evening. SD of daily noise in one person about 0.3 - 0.5 kg (Orsama 2014 (to be verified)); the 7-day mean is much more stable. Treat changes below 1 kg within a week as noise; use at least 2 - 4 weeks for real trends.
- Weighing protocol: same scale on a hard flat floor, same time (morning, after toilet, before food/drink, similar clothing). Prefer daily weighing plus smoothing over single weekly weigh-ins (daily self-weighing is associated with better weight control; Steinberg 2015, Zheng 2015 review).
- Smoothing:
  - Simple moving average over 7 days (4-week window for trends).
  - Exponentially weighted: Trend_t = Trend_{t-1} + alpha * (W_t - Trend_{t-1}), alpha = 0.1 as in The Hacker's Diet (John Walker), equivalent to about a 19-day window (alpha = 2/(N+1)). Initialize with the first weigh-in; with irregular gaps scale alpha by days elapsed: alpha_eff = 1 - (1 - 0.1)^days.
  - Optional: robust linear regression slope over the last 14 - 28 days for kg/week.
- Meaningful change: a net weekly trend above about 0.25 kg/week sustained for 3+ weeks is real. Healthy loss rate: 0.5 - 1 kg/week (1 - 2 lb; CDC, NHS, NIDDK, NHLBI), not more than about 1% of body weight per week; faster in the first week from water. Healthy gain (in underweight, with a doctor): 0.25 - 0.5 kg/week.
- Clinically significant unintentional weight loss (flag with "talk to a doctor"):
  - General rule: >= 5% of body weight in 6 - 12 months (or 10 lb / 4.5 kg in 6 - 12 months) (Bouras 2004; Gaddey and Holder, Am Fam Physician 2014; Wong 2013).
  - MDS/geriatrics: >= 5% in 1 month, >= 7.5% in 3 months, >= 10% in 6 months.
  - GLIM 2019: > 5% within the past 6 months, or > 10% beyond 6 months.
  - MUST (BAPEN): unplanned loss 5 - 10% in 3 - 6 months scores 1; > 10% scores 2. NICE CG32: malnutrition risk if BMI < 18.5, unintentional loss > 10% in 3 - 6 months, or BMI < 20 with > 5% loss.
  - Also worth a flag: sustained gain > 2 kg in 24 h or > 5 kg in a week (edema, heart failure monitoring; only for known conditions; the app cannot diagnose).
- Implementation hint: compute % change = (trend_now - trend_then) / trend_then using smoothed values (7-day mean) at 30, 90, 180 and 365 days; compare with the thresholds above; show only when the history spans the window; label "unplanned loss?" because the app cannot know intent.

## 7. Responsible presentation

- Wording: describe, do not judge. Prefer "BMI 27.3 - in the overweight range" over "you are overweight/fat"; "below the typical healthy range" over "underweight!"; avoid "obese" in headline text, use "BMI in obesity range"; avoid "ideal", "perfect", "bad"; person-first language; no red alarm colors for mild deviations; no emoji judgments; no comparison to other household members.
- Show the range as a band ("typical healthy range for 175 cm: 56.7 - 76.6 kg"), the distance in kg, and the trend, not a single target.
- Disclaimer: "General information, not medical advice. BMI is a screening measure and does not account for muscle, age, ethnicity, or body shape. Talk to a doctor for personal advice." Keep it short, next to the category, plus a one-time setup notice.
- Exclusions: show no category or target for under 18 (use the pediatric method or hide), pregnancy and breastfeeding (weight gain follows IOM/NASEM 2009 guidelines based on pre-pregnancy BMI), competitive/strength athletes, people with edema/heart failure/kidney disease, amputees, frail or very old people with special needs, people with an eating disorder history. Offer per-profile toggles: "hide categories", "hide targets", "weight only".
- Eating disorders (NEDA, NICE NG69, Beat): showing numbers, targets and "kg to lose" can trigger relapse. Provide an easy opt-out of all derived values; never praise loss or gamify; never set goals below BMI 18.5; do not display "kg to underweight", calorie deficits or streaks; do not show calorie targets that imply restriction. Consider a gentle message if BMI < 17 or loss exceeds the thresholds: "Consider talking to a doctor or counselor", with a local helpline (do not diagnose).
- Privacy: a household display is shared; weight is sensitive health data (GDPR Art. 9). Per-person profile, off by default on the main screen, explicit enable, local storage, no cloud.
- Do not use language implying weight is a moral or aesthetic score; do not nudge toward "ideal weight" formulas.

## 8. Recommended minimal set for a household weight display

1. Weight, 7-day mean, EMA trend (alpha 0.1), kg/week slope over 14 - 28 days.
2. BMI (w/H^2) with WHO adult category (18+), healthy-weight range 18.5*H^2 to 25*H^2 and kg distance; optional ethnicity switch (Asian cutoffs 23/27.5 as risk note); soft 65+ note.
3. For 2 - 19: LMS percentile/z category (CDC under 20, or WHO 5 - 19) only, no kg target; default off for minors.
4. Optional: BMR (Mifflin-St Jeor) and TDEE range, shown as an estimate. BF% only from a BIA scale if the device provides it; otherwise omit, or show Deurenberg/CUN-BAE with a +/- 5 label.
5. Alerts: unplanned-loss thresholds on smoothed weights (5% / 6 - 12 months general; 5% / 30 d, 7.5% / 90 d, 10% / 180 d), presented as "consider seeing a doctor".

Skip: ideal-weight formulas, BSA, LBM.

## 9. Additional information about the person that improves precision

Figures in this section are approximate and their sources are marked "(to be verified)". Ranking: [A] most gain for least effort, [B] useful, [C] niche.

1. Waist circumference and waist-to-height ratio (WHtR) [A]
   - Adds fat distribution, which BMI lacks; predicts cardiometabolic risk beyond BMI. WHtR = waist/height (same unit). Cutoff 0.5 ("keep your waist below half your height"): 0.4 - 0.49 low/healthy, 0.5 - 0.59 increased risk, >= 0.6 high risk (NICE NG246 2025; Ashwell 2012 meta-analysis: WHtR 0.5 detects cardiometabolic risk better than BMI, about the same cutoff across sexes, ages and ethnic groups). Waist cutoffs (WHO/IDF): men > 94 cm increased, > 102 cm high; women > 80 cm increased, > 88 cm high; South Asian/Chinese/Japanese (IDF): men >= 90, women >= 80. A normal-BMI person with WHtR >= 0.5 ("normal weight central obesity") has higher risk; this reclassifies a notable share (10 - 20% of normal-BMI adults).
   - Practical: one tape measurement, asked monthly, optional. Measure at navel level / midpoint between lowest rib and hip bone, after exhaling.
   - Sources (to be verified): Ashwell M et al., Obes Rev 2012;13:275; NICE NG246 https://www.nice.org.uk/guidance/ng246; WHO waist circumference report 2008 https://www.who.int/publications/i/item/9789241501491.

2. Ethnicity / ancestry [A]
   - Changes BMI action points and expected body fat. WHO 2004: Asian 23.0 (increased risk) / 27.5 (high risk). NICE (PH46 2013, reaffirmed in NG246 2025): for South Asian, Chinese, other Asian, Middle Eastern, Black African and African-Caribbean adults use 23 - 27.4 as the increased-risk band and >= 27.5 as high risk (thresholds lowered by 2.5 kg/m2). Body fat at equal BMI (Deurenberg-Yap 2000/2002): Asians have about 3 - 5 percentage points more fat than white people (Chinese about 3, Indonesian about 4, Thai about 5); Polynesians and Black people have less fat and more lean mass (Black adults about 2 - 5 points lower; Polynesian BMI cutoffs shifted up by about 2 - 4). Diabetes risk in South Asians at BMI 23 equals that of white people at about 28 - 30 (Gray, Diabetes Care 2013; Caleyachetty, Lancet Diabetes Endocrinol 2021: BMI for equal diabetes risk 23.9 South Asian, 26.9 Black, versus 30 white).
   - Practical: one-time profile choice; optional and self-described; store as "BMI cutoff set" (WHO standard / lower Asian-and-others).
   - Sources (to be verified): WHO Lancet 2004;363:157; NICE PH46 https://www.nice.org.uk/guidance/ph46; Deurenberg-Yap M, Deurenberg P, Obes Rev 2002;3:141; Caleyachetty R et al., Lancet Diabetes Endocrinol 2021;9:419.

3. Activity level and athletic / muscular build [A]
   - BMI overestimates fatness in muscular people (strength athletes can have BMI 27 - 32 with 10 - 15% fat). Activity level also sets PAL for TDEE (1.2 - 1.9; misreporting +/- 15 - 25%). With a strength-training flag: suppress the BMI category or show only WHtR; BMI-based fat estimates are also unreliable.
   - Practical: one question "regular strength training / athlete?" plus activity level (5 options).
   - Sources (to be verified): Ode JJ et al., Med Sci Sports Exerc 2007;39:403; FAO/WHO/UNU 2004 https://www.fao.org/3/y5686e/y5686e00.htm.

4. Pregnancy / lactation [A, as exclusion]
   - BMI category and healthy range are invalid in pregnancy; use pre-pregnancy BMI and NASEM/IOM 2009 total weight gain ranges (singleton): underweight 12.5 - 18 kg, normal 11.5 - 16, overweight 7 - 11.5, obese 5 - 9. Lactation needs about +330 - 500 kcal/day (first 6 months; FAO/EFSA about +500); weight retention is normal.
   - Practical: a single yes/no (plus due date); a hard switch that disables categories and targets. Mandatory.
   - Sources (to be verified): https://www.nationalacademies.org/our-work/weight-gain-during-pregnancy-reexamining-the-guidelines; EFSA DRV energy 2013.

5. Age in months (children) [A for children]
   - BMI percentile requires age in months (z changes rapidly; an error of a year at age 10 can shift the percentile by 15 - 30 points). Puberty stage (Tanner) is not used by CDC/WHO BMI-for-age charts; clinical use only by a pediatrician. Height must be measured accurately (stature from age 2).
   - Practical: date of birth (not age in years) is cheap and exact. Puberty stage: skip.
   - Sources (to be verified): CDC growth charts https://www.cdc.gov/growthcharts/; WHO 2007 reference.

6. Standardized weighing: time, clothing, scale [A]
   - Reduces noise: morning post-void pre-meal weights are 0.5 - 1 kg lower than evening; clothing 0.5 - 1.5 kg; heavy meals/fluids 0.5 - 2 kg; menstrual cycle +0.5 - 2 kg water around the luteal phase. The app can store time of day and a tag (morning/evening) and compare like with like, or correct with per-user typical offsets (the EMA already helps).
   - Practical: free (time stamp from the device); a "clothed" toggle is easy.
   - Sources (to be verified): Orsama AL et al., Obes Facts 2014;7 (page to be verified); Steinberg DM, J Acad Nutr Diet 2015;115:511; Zheng Y et al., Obesity 2015.

7. Chronic conditions affecting fluid (edema, kidney disease, heart failure, diuretics, dialysis) [B, as exclusion / different use]
   - Weight swings reflect fluid, not tissue; BMI and BIA are invalid. In heart failure the clinical rule is a gain of > 1 kg/day or > 2 kg in 3 days (or > 2 kg/week) = call the clinic (AHA/ESC patient guidance). Dry weight after dialysis is the reference.
   - Practical: a single "fluid-related condition" checkbox switching to a "daily change alert" mode and hiding BMI/fat. Medically sensitive; present as "tell your care team".
   - Sources (to be verified): ESC HF guidelines 2021 (McDonagh, Eur Heart J 2021;42:3599); AHA HF patient pages https://www.heart.org.

8. Amputation (BMI corrections) [C]
   - Missing limb mass lowers weight without changing height, so BMI underestimates. Segment percentages of body weight (Osterkamp 1995 / Winter): hand 0.6%, forearm 1.6%, upper arm 2.7%, whole arm about 5%; foot 1.5%, below knee (shank + foot) 5.9%, whole leg about 16%. Adjusted weight = measured / (1 - sum of missing %); then BMI as usual. Prosthesis weight not included.
   - Practical: dropdown by segment; niche, but easy to offer under "Other conditions".
   - Sources (to be verified): Osterkamp LK, Nutr Clin Pract 1995;10:24; ADA Nutrition Care Manual amputee adjustment.

9. Menopause status [B]
   - After menopause body fat % rises at equal BMI and distributes more centrally (about +2 - 5 points over the transition; weight gain about 0.5 kg/year is midlife age-related); BMR falls modestly with age (Mifflin already includes age); menopause itself adds little (about 0 - 50 kcal). It shifts interpretation toward WHtR over BMI, not a formula change.
   - Practical: optional yes/no; low yield. Skip unless body fat is shown.
   - Sources (to be verified): Greendale GA et al. (SWAN), JCI Insight 2019;4:e124865; Lovejoy JC, Int J Obes 2008;32:949.

10. Waist-to-hip ratio and hip circumference [B]
    - WHR cutoffs (WHO 2008): men >= 0.90, women >= 0.85 substantial risk. WHtR is generally as good or better (Savva 2013; Ashwell 2012) and needs one measure, so hip only adds value if WHR is wanted. Hip is also an input for Bergman's BAI = hip(cm)/H^1.5 - 18, which is poorly validated (error similar to BMI); do not use.
    - Practical: second measurement, ask rarely; recommend WHtR instead.
    - Sources (to be verified): WHO waist circumference and waist-hip ratio report 2008; Savva SC et al., Int J Obes 2013 (citation to be verified); Bergman RN, Obesity 2011;19:1083.

11. Neck circumference [C]
    - Independent marker of upper-body fat and obstructive sleep apnea risk (> 40 cm men, > 35 - 37 cm women are common screening cutoffs; Ben-Noun 2001: men >= 37 cm, women >= 34 cm correlate with overweight). The US Navy body fat formula uses neck and waist (men: BF% = 495 / (1.0324 - 0.19077 log10(waist - neck) + 0.15456 log10(h)) - 450, cm; women add hip) with about +/- 3 - 4% error versus DXA in military samples, similar to or better than BMI-based estimates.
    - Practical: a second tape measurement; modest benefit only if body fat is shown.
    - Sources (to be verified): Ben-Noun L et al., Obes Res 2001;9:470; Hodgdon JA, Beckett MB, Naval Health Research Center reports 1984.

12. Body frame size (wrist circumference, elbow breadth) [C]
    - Historic idea (Metropolitan Life tables) to shift ideal weight by +/- 10%; r = height / wrist circumference: > 10.4 small frame, 9.6 - 10.4 medium, < 9.6 large (men; women use different bands). Evidence that frame size adds predictive value beyond BMI is weak; current guidelines do not use it. Skip.
    - Sources (to be verified): Grant JP et al., Am J Clin Nutr 1981;34:2531; Metropolitan Life Insurance tables 1983.

13. Smoking status [C]
    - No formula change; smokers weigh about 2 - 4 kg less on average; quitting causes about 4 - 5 kg average gain over one year (Aubin, BMJ 2012: 4.5 kg at 12 months), which is small relative to the health benefit. A context message only ("weight gain after quitting is common").
    - Sources (to be verified): Aubin HJ et al., BMJ 2012;345:e4439.

14. BIA impedance values from the scale [B, if available]
    - Raw impedance Z (resistance R, reactance Xc; phase angle = atan(Xc/R)) can drive a validated equation instead of a vendor's proprietary fat %. Example: Kyle 2001 FFM = -4.104 + 0.518*h^2/R + 0.231 w + 0.130 Xc + 4.229 s (s = 1 male, 0 female), SEE about 2 kg, ages 22 - 94 (multi-frequency 50 kHz clinical device; not necessarily valid for consumer foot-to-foot scales). Trending R at constant conditions also detects fluid shifts. The accuracy gain over vendor numbers on consumer hardware is unknown.
    - Practical: only if the scale exposes raw impedance; otherwise ignore. Always label as an estimate.
    - Sources (to be verified): Kyle UG et al., Clin Nutr 2004;23:1226; Kyle UG et al., Clin Nutr 2001;20 (citation to be verified); Ward LC, Nutrients 2019.

Prioritized list (best accuracy for least effort):
1. Date of birth (age in months) and sex: exact, free.
2. Height measured and updated (especially elderly shrinkage and teens).
3. Pregnancy/lactation flag: exclusion rule.
4. Waist circumference -> WHtR (one tape measure; the most important add-on to BMI).
5. Ethnicity group -> BMI cutoff set and fat expectation.
6. Strength-training/athlete flag and activity level.
7. Fluid-related condition / amputation flags: exclusions or corrections.
8. Weighing time of day and clothing tags (free from the device clock).
9. Raw BIA values if the scale exposes them.

Skip: frame size, smoking, menopause, neck/hip, BAI (small or unproven gain).

## Sources (canonical pages)

- WHO BMI classification: https://www.who.int/data/gho/data/themes/topics/topic-details/GHO/body-mass-index ; https://www.who.int/news-room/fact-sheets/detail/obesity-and-overweight
- WHO expert consultation, Appropriate body-mass index for Asian populations, Lancet 2004;363:157-163: https://doi.org/10.1016/S0140-6736(03)15268-3
- CDC adult BMI: https://www.cdc.gov/bmi/adult-calculator/bmi-categories.html ; child BMI: https://www.cdc.gov/bmi/child-teen-calculator/bmi-categories.html
- CDC growth charts and LMS data: https://www.cdc.gov/growthcharts/percentile_data_files.htm ; https://www.cdc.gov/growthcharts/extended-bmi.htm
- WHO growth reference 5 - 19: https://www.who.int/tools/growth-reference-data-for-5to19-years ; WHO child growth standards: https://www.who.int/tools/child-growth-standards
- NHLBI BMI/obesity: https://www.nhlbi.nih.gov/health/educational/lose_wt/BMI/bmicalc.htm
- NICE NG246 (overweight and obesity management 2025): https://www.nice.org.uk/guidance/ng246 ; NICE PH46: https://www.nice.org.uk/guidance/ph46 ; NICE CG32 nutrition support: https://www.nice.org.uk/guidance/cg32
- Winter JE et al., BMI and all-cause mortality in older adults, Am J Clin Nutr 2014;99:875: https://doi.org/10.3945/ajcn.113.068122
- Cederholm T et al., GLIM criteria, Clin Nutr 2019: https://doi.org/10.1016/j.clnu.2018.08.002
- BAPEN MUST: https://www.bapen.org.uk/screening-and-must/must/
- Rubino F et al., Definition and diagnostic criteria of clinical obesity, Lancet Diabetes Endocrinol 2025: https://doi.org/10.1016/S2213-8587(24)00316-4
- Devine BJ 1974 Drug Intell Clin Pharm 8:650; Robinson JD 1983 Am J Hosp Pharm 40:1016; Miller DR 1983 Am J Hosp Pharm 40:1622; Hamwi GJ 1964 Therapy of Diabetes Mellitus and Related Disorders (ADA); overview: https://en.wikipedia.org/wiki/Human_body_weight#Ideal_body_weight
- Peterson CM et al., Am J Clin Nutr 2016;103:1197: https://doi.org/10.3945/ajcn.115.121178
- Mifflin MD et al., Am J Clin Nutr 1990;51:241: https://doi.org/10.1093/ajcn/51.2.241 ; Frankenfield D et al., J Am Diet Assoc 2005;105:775: https://doi.org/10.1016/j.jada.2005.02.005
- Roza AM, Shizgal HM, Am J Clin Nutr 1984;40:168: https://doi.org/10.1093/ajcn/40.1.168
- Katch-McArdle: McArdle, Katch, Katch, Exercise Physiology (textbook).
- FAO/WHO/UNU Human energy requirements 2004: https://www.fao.org/3/y5686e/y5686e00.htm
- Deurenberg P et al., Br J Nutr 1991;65:105: https://doi.org/10.1079/BJN19910073 ; Gallagher D et al., Am J Clin Nutr 2000;72:694: https://doi.org/10.1093/ajcn/72.3.694 ; Gomez-Ambrosi J et al. (CUN-BAE), Obesity 2012 (volume/page to be verified); PubMed: https://pubmed.ncbi.nlm.nih.gov/?term=CUN-BAE+Gomez-Ambrosi
- Boer P, Am J Physiol 1984;247:F632; James WPT 1976 Research on Obesity (HMSO); Hume R, J Clin Pathol 1966;19:389; Janmahasatian S et al., Clin Pharmacokinet 2005;44:1051.
- Mosteller RD, NEJM 1987;317:1098; Du Bois D, Du Bois EF, Arch Intern Med 1916;17:863.
- Kyle UG et al., Bioelectrical impedance analysis part I/II, Clin Nutr 2004;23:1226, 1430: https://doi.org/10.1016/j.clnu.2004.06.004 ; Achamrah N et al., Clin Nutr 2018: https://pubmed.ncbi.nlm.nih.gov/?term=Achamrah+bioelectrical+impedance
- Walker J, The Hacker's Diet: https://www.fourmilab.ch/hackdiet/ (chapter "Trend")
- Hall KD et al., Lancet 2011;378:826: https://doi.org/10.1016/S0140-6736(11)60812-X
- CDC healthy weight loss: https://www.cdc.gov/healthy-weight-growth/losing-weight/index.html ; NHS: https://www.nhs.uk/better-health/lose-weight/
- Gaddey HL, Holder K, Unintentional weight loss in older adults, Am Fam Physician 2014;89:718: https://www.aafp.org/pubs/afp/issues/2014/0501/p718.html
- Steinberg DM et al., daily self-weighing, J Acad Nutr Diet 2015;115:511.
- NEDA: https://www.nationaleatingdisorders.org ; NICE NG69 eating disorders: https://www.nice.org.uk/guidance/ng69 ; NASEM 2009 weight gain during pregnancy: https://www.nationalacademies.org/our-work/weight-gain-during-pregnancy-reexamining-the-guidelines
- AMA BMI policy 2023: https://www.ama-assn.org/press-center/press-releases/ama-adopts-new-policy-clarifying-role-bmi-measure-health
