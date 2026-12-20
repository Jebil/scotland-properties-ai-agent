package com.scotland.propertyagent.service.ai;

import com.scotland.propertyagent.model.ExtractedPropertyMetadata;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * REF-02: Deterministic regex-based property metadata parser used when local Ollama is offline
 * or if JSON synthesis encounters an error.
 */
@Component
public class HeuristicMetadataExtractor {

    private static final Pattern WC_PATTERN = Pattern.compile(
        "\\b(?:"
        + "cloakroom(?:\\s+w\\.?c\\.?)?"
        + "|downstairs\\s+(?:w\\.?c\\.?|toilet|cloakroom)"
        + "|ground[\\s-]+floor\\s+(?:w\\.?c\\.?|toilet|cloakroom)"
        + "|guest\\s+(?:w\\.?c\\.?|toilet|cloakroom)"
        + "|separate\\s+(?:w\\.?c\\.?|toilet)"
        + "|additional\\s+(?:w\\.?c\\.?|toilet)"
        + "|two[\\s-]+piece\\s+(?:w\\.?c\\.?|cloakroom)"
        + "|(?:w\\.?c\\.?|toilet)\\s+(?:off|accessed\\s+from)\\s+(?:the\\s+)?(?:hall|hallway|vestibule|utility|porch)"
        + "|utility\\s+(?:room|space|area)?\\s*(?:and|with|,)\\s*(?:a\\s+)?(?:handy\\s+|convenient\\s+|spacious\\s+|modern\\s+|useful\\s+|separate\\s+)?(?:w\\.?c\\.?|toilet|cloakroom)"
        + "|(?:(?:convenient|handy|useful|spacious|modern|separate)\\s+)?(?:w\\.?c\\.?|toilet|cloakroom)\\s+(?:completes|completing)\\s+(?:the\\s+)?(?:ground[\\s-]+floor|lower[\\s-]+level|downstairs)"
        + ")\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern ENSUITE_PATTERN = Pattern.compile(
        "\\b(?:en-?suite|en\\s+suite|master\\s+en)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern UTILITY_PATTERN = Pattern.compile(
        "\\butility\\s+(?:room|space|area)\\b|\\bseparate\\s+utility\\b|\\butility\\b(?!\\s*bill)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STUDY_WORD_PATTERN = Pattern.compile(
        "\\b(?:study\\s+room|home\\s+office|dedicated\\s+office|study/bedroom|bedroom/study|study|office\\s+room)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STUDY_RECONCILE_PATTERN = Pattern.compile(
        "\\b(?:study\\s+room|home\\s+office|dedicated\\s+office|study/bedroom|bedroom/study|study|office\\s+(?:room|space|area|is\\b|\\d))\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern NON_RESIDENTIAL_OFFICE_PATTERN = Pattern.compile(
        "\\b(?:post|sorting|estate|ticket|booking|council|solicitors?|branch|head|box|sales|letting)\\s+office\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern GARAGE_WORD_PATTERN = Pattern.compile(
        "\\bgarage\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern GARAGE_CONVERSION_PATTERN = Pattern.compile(
        "\\b(?:converted\\s+garage|garage\\s+conversion)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern INTEGRAL_GARAGE_PATTERN = Pattern.compile(
        "\\b(?:integral|integrated)\\s+(?:double\\s+|single\\s+)?garage\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DETACHED_GARAGE_PATTERN = Pattern.compile(
        "\\bdetached\\s+(?:double\\s+|single\\s+)?garage\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern ATTACHED_GARAGE_PATTERN = Pattern.compile(
        "\\battached\\s+(?:double\\s+|single\\s+)?garage\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DOUBLE_GARAGE_PATTERN = Pattern.compile(
        "\\bdouble\\s+garage\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TANDEM_GARAGE_PATTERN = Pattern.compile(
        "\\btandem\\s+garage\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SINGLE_GARAGE_PATTERN = Pattern.compile(
        "\\bsingle\\s+garage\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DRIVEWAY_4_PATTERN = Pattern.compile(
        "\\b(?:four[-\\s]+car|4[-\\s]*car|4\\+\\s*cars?|up\\s+to\\s+4\\s+cars|space\\s+for\\s+(?:4|four)\\s+cars)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DRIVEWAY_3_PATTERN = Pattern.compile(
        "\\b(?:triple\\s+(?:monoblock\\s+)?driveway|three[-\\s]+car|3[-\\s]*car|3\\+\\s*cars?|for\\s+(?:3|three)\\s+cars|space\\s+for\\s+(?:3|three)\\s+cars)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LOWER_EXPLICIT_EPC_PATTERN = Pattern.compile(
        "\\bepc\\s+(?:rating|band|grade)\\s*(?:is|of|:|-|–)\\s*([a-g])\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern WALKIN_CONDITION_PATTERN = Pattern.compile(
        "\\b(?:walk[-\\s]+in\\s+(?:condition|order|decorative\\s+order)|move[-\\s]+in\\s+(?:condition|order)|"
        + "walk[-\\s]+in(?!\\s+(?:shower|wet\\s*room|wardrobe|closet|cupboard|pantry|larder|bay))|"
        + "immaculate(?:ly\\s+presented)?|show\\s+home\\s+condition)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern RENOVATION_NEEDED_PATTERN = Pattern.compile(
        "\\b(?:renovation|modernisation|modernization|in\\s+need\\s+of\\s+upgrade|requires\\s+upgrading|"
        + "requiring\\s+upgrading|full\\s+refurbishment)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern PATIO_FRENCH_PATTERN = Pattern.compile(
        "\\b(?:french\\s+doors?|patio\\s+doors?|bi[-\\s]?fold(?:ing)?\\s+doors?|sliding\\s+doors?|"
        + "doors?\\s+opening\\s+directly\\s+onto|direct\\s+access\\s+to\\s+the\\s+rear\\s+garden)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern ENCLOSED_GARDEN_PATTERN = Pattern.compile(
        "\\b(?:enclosed|fenced|child[-\\s]*safe|private\\s+rear\\s+garden|secure\\s+rear\\s+garden)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern EXTENSION_POTENTIAL_PATTERN = Pattern.compile(
        "\\b(?:extension|generous\\s+plot|corner\\s+plot|substantial\\s+plot|additional\\s+lawn\\s+space\\s+to\\s+the\\s+side)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SOLAR_PATTERN = Pattern.compile("\\bsolar\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern GAS_HEATING_PATTERN = Pattern.compile(
        "\\b(?:gas\\s+central\\s+heating|gas\\s+heating|gch)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern HEAT_PUMP_PATTERN = Pattern.compile(
        "\\b(?:heat\\s+pump|air\\s+source)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern ELECTRIC_HEATING_PATTERN = Pattern.compile(
        "\\b(?:electric\\s+heating|electric\\s+storage)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern DISTRICT_HEATING_PATTERN = Pattern.compile(
        "\\bdistrict\\s+heating\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern ORIENT_SW_PATTERN = Pattern.compile("\\bsouth[-\\s]+west(?:\\s+facing)?\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORIENT_SE_PATTERN = Pattern.compile("\\bsouth[-\\s]+east(?:\\s+facing)?\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORIENT_NW_PATTERN = Pattern.compile("\\bnorth[-\\s]+west[-\\s]+facing\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORIENT_NE_PATTERN = Pattern.compile("\\bnorth[-\\s]+east[-\\s]+facing\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORIENT_W_PATTERN = Pattern.compile("\\bwest[-\\s]+facing(?:\\s+(?:rear\\s+)?garden)?\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORIENT_E_PATTERN = Pattern.compile("\\beast[-\\s]+facing(?:\\s+(?:rear\\s+)?garden)?\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORIENT_N_PATTERN = Pattern.compile("\\bnorth[-\\s]+facing(?:\\s+(?:rear\\s+)?garden)?\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern DRIVEWAY_2_PATTERN = Pattern.compile(
        "\\b(?:double\\s+(?:monoblock\\s+)?driveway|two[-\\s]+car|2[-\\s]*car|for\\s+(?:2|two)\\s+cars|space\\s+for\\s+(?:2|two)\\s+(?:cars|vehicles)|multiple\\s+(?:cars|vehicles)|several\\s+cars|multi[-\\s]?car|ample\\s+driveway)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DRIVEWAY_GENERAL_PATTERN = Pattern.compile(
        "\\b(?:driveway|monoblock\\s+drive|off[-\\s]+street\\s+parking|allocated\\s+parking|dedicated\\s+parking|private\\s+parking|residents?\\s+parking|allocated\\s+space|parking\\s+space)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SOUTH_GARDEN_PATTERN = Pattern.compile(
        "\\b(?:south[-\\s]+facing(?:\\s+(?:rear\\s+)?garden)?|sunny\\s+rear(?:\\s+garden)?)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern EV_CHARGER_PATTERN = Pattern.compile(
        "\\b(?:ev\\s+charg(?:er|ing)|electric\\s+vehicle\\s+charg(?:er|ing)|pod\\s*point|zappi)\\b",
        Pattern.CASE_INSENSITIVE
    );

    // Quiet Life & Country / Rural land, outdoor space & gated privacy patterns
    private static final Pattern ACRES_NUMERIC_PATTERN = Pattern.compile(
        "(?:approx(?:imately)?\\.?\\s*|extending\\s+to\\s*|around\\s*|about\\s*|circa\\s*|set\\s+in\\s*|over\\s*)?"
        + "(\\d+(?:\\.\\d+)?)\\s*(?:of\\s+an\\s+)?acres?\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern HECTARES_NUMERIC_PATTERN = Pattern.compile(
        "(?:approx(?:imately)?\\.?\\s*|extending\\s+to\\s*|around\\s*|about\\s*|circa\\s*|set\\s+in\\s*)?"
        + "(\\d+(?:\\.\\d+)?)\\s*hectares?\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern FRACTIONAL_ACRE_PATTERN = Pattern.compile(
        "\\b(half|quarter|third)(?:\\s+of)?\\s+an?\\s+acre\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SUBSTANTIAL_LAND_PATTERN = Pattern.compile(
        "\\b(?:extensive\\s+(?:garden(?:\\s+grounds)?|grounds|land|plot|lawns?)|substantial\\s+(?:grounds|plot|land|gardens?)|"
        + "generous\\s+(?:plot|grounds|gardens?|outdoor\\s+space)|large\\s+(?:plot|grounds|wrap[-\\s]?around\\s+gardens?|rear\\s+gardens?)|"
        + "wrap[-\\s]?around\\s+(?:gardens?|grounds|plot)|mature\\s+(?:private\\s+)?grounds|landscaped\\s+grounds|"
        + "private\\s+grounds|set\\s+in\\s+(?:its\\s+)?own\\s+grounds|plenty\\s+of\\s+outdoor\\s+space|"
        + "spacious\\s+outdoor\\s+space|acreage|smallholding|paddocks?|grazing\\s+land|woodland|orchard|"
        + "sweeping\\s+driveway|walled\\s+grounds|walled\\s+gardens?)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern GATED_PROPERTY_PATTERN = Pattern.compile(
        "\\b(?:electric\\s+gates?|automated\\s+gates?|remote[-\\s]?controlled\\s+gates?|"
        + "gated\\s+(?:entrance|driveway|access|plot|grounds|development|courtyard|frontage|property|estate)|"
        + "private\\s+gates?|wrought[-\\s]?iron\\s+gates?|stone[-\\s]?pillared\\s+gates?|double\\s+gates?|secure\\s+gated)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SECLUDED_RURAL_PATTERN = Pattern.compile(
        "\\b(?:secluded|no\\s+immediate\\s+neighbours|no\\s+near\\s+neighbours|private\\s+lane|private\\s+track|"
        + "rural\\s+(?:setting|location|retreat|idyll|aspect)|open\\s+countryside|uninterrupted\\s+(?:countryside\\s+|panoramic\\s+)?views|"
        + "panoramic\\s+(?:countryside\\s+|hill\\s+|loch\\s+)?views|surrounded\\s+by\\s+(?:open\\s+)?(?:countryside|fields|farmland)|"
        + "hamlet|idyllic\\s+(?:rural\\s+)?setting|tranquil\\s+setting|loch\\s+views?|river\\s+frontage|farmhouse|steading|crofthouse)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SEMI_RURAL_PATTERN = Pattern.compile(
        "\\b(?:semi[-\\s]?rural|village\\s+(?:edge|location|setting|outskirts)|countryside\\s+views?|edge\\s+of\\s+(?:the\\s+)?village|"
        + "cul[-\\s]de[-\\s]sac|quiet\\s+(?:country\\s+)?lane|peaceful\\s+(?:location|setting|position)|cottage)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern OUTBUILDINGS_PATTERN = Pattern.compile(
        "\\b(?:outbuildings?|barns?|stables?|loose\\s+box(?:es)?|steading|byre|stone\\s+bothy|"
        + "detached\\s+workshop|large\\s+workshop|annexe|granny\\s+flat|menage|riding\\s+arena|"
        + "paddock|tack\\s+room|hay\\s+store|tractor\\s+shed|kennels|polytunnel)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern WOOD_STOVE_AGA_PATTERN = Pattern.compile(
        "\\b(?:wood[-\\s]?burning\\s+stove|wood\\s+burner|log[-\\s]?burning\\s+stove|log\\s+burner|"
        + "multi[-\\s]?fuel\\s+stove|aga|rayburn)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern OIL_HEATING_PATTERN = Pattern.compile(
        "\\b(?:oil[-\\s]?fired|oil\\s+central\\s+heating|oil\\s+heating)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern LPG_HEATING_PATTERN = Pattern.compile(
        "\\b(?:lpg\\s+(?:central\\s+)?heating|calor\\s+gas)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern BIOMASS_HEATING_PATTERN = Pattern.compile(
        "\\b(?:biomass\\s+boiler|biomass\\s+heating)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SEPTIC_TANK_PATTERN = Pattern.compile(
        "\\b(?:septic\\s+tank|private\\s+drainage|bio[-\\s]?digester)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PRIVATE_WATER_PATTERN = Pattern.compile(
        "\\b(?:private\\s+water\\s+supply|borehole|spring\\s+water)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern RURAL_BROADBAND_PATTERN = Pattern.compile(
        "\\b(?:starlink|fibre\\s+broadband|full\\s+fibre)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern EPC_EXTRACT_GROUP = Pattern.compile(
        "(?i)\\bepc\\b(?:\\s*(?:rating|band|grade|score|certificate))?(?:\\s*(?:is|of|:|-|–)\\s*|\\s+(?:band|rating|grade)\\s+)((?-i:[A-G]))\\b(?!\\s+[a-z])"
    );

    private static final Pattern DIRECT_NEGATION_PATTERN = Pattern.compile(
        "(?:\\b(?:no|not|without|lacks?|lacking|neither|nor|absent|none|non[-\\s]+)\\s*(?:a|an|any|the)?\\s*$"
        + "|\\b(?:does\\s+not|doesn't|do\\s+not|don't)\\s+(?:have|include|feature|contain|offer|benefit\\s+from)\\s*(?:a|an|any|the)?\\s*$"
        + "|\\bno\\s+(?:sign|evidence|mention)\\s+of\\s*(?:a|an|any|the)?\\s*$)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern OR_LIST_NEGATION_PATTERN = Pattern.compile(
        "\\b(?:no|neither|without|lacks?|lacking)\\s+[^.;,\\n\\r]{1,28}\\b(?:or|nor)\\s+(?:a|an|any|the)?\\s*$",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TRAILING_ABSENCE_PATTERN = Pattern.compile(
        "(?:is|are|:|-)?\\s*(?:not\\s+(?:shown|marked|present|mentioned|confirmed|indicated|featured|detailed|visible|feasible|discernible|provided|included|available)|absent|missing|none\\b|unavailable|(?:feasibility\\s+)?depends\\s+on\\s+external\\s+planning)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern ENSUITE_EVIDENCE_PATTERN = Pattern.compile(
        "\\b(?:en-?suite|en\\s+suite|master\\s+en|jack\\s*(?:&|and)\\s*jill)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DOWNSTAIRS_WC_HALL_PATTERN = Pattern.compile(
        "(?:(?:entrance\\s+hall(?:way)?|reception\\s+hall(?:way)?|hallway|hall|vestibule|ground\\s+floor|lower\\s+level)\\b[^.;\\n]{0,90}\\b(?:w\\.?c\\.?|toilet|cloakroom)\\b|\\bw\\.?c\\.?\\s*(?:is\\s*)?\\(?\\s*\\d+(?:\\.\\d+)?\\s*(?:m\\b|'|ft\\b))",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern GARDEN_DOOR_EVIDENCE_PATTERN = Pattern.compile(
        "\\b(?:french\\s+doors|patio\\s+doors|bi-?fold(?:\\s+doors)?|sliding\\s+(?:glass\\s+)?doors|doors\\s+opening\\s+directly\\s+onto|direct\\s+(?:rear\\s+)?garden\\s+access|direct\\s+access\\s+to\\s+(?:the\\s+)?(?:rear\\s+)?garden)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern LIVING_GARDEN_DOORS_PATTERN = Pattern.compile(
        "(?:\\b(?:lounge|living\\s+room|living\\s+area|family\\s+room|sitting\\s+room|sun\\s+room)\\b[^.;\\n]{0,80}\\b(?:french\\s+doors|patio\\s+doors|bi-?fold(?:\\s+doors)?|sliding\\s+(?:glass\\s+)?doors|doors\\s+(?:leading|opening)\\s+(?:to|onto)|direct\\s+(?:rear\\s+)?garden\\s+access|direct\\s+access\\s+to\\s+(?:the\\s+)?(?:rear\\s+)?garden)\\b"
        + "|\\b(?:french\\s+doors|patio\\s+doors|bi-?fold(?:\\s+doors)?|sliding\\s+(?:glass\\s+)?doors)\\b[^.;\\n]{0,60}\\b(?:lounge|living\\s+room|living\\s+area|family\\s+room|sitting\\s+room|sun\\s+room)\\b)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern KITCHEN_GARDEN_DOORS_PATTERN = Pattern.compile(
        "(?:\\b(?:kitchen|dining|diner)\\b[^.;\\n]{0,70}\\b(?:french\\s+doors|patio\\s+doors|bi-?fold(?:\\s+doors)?|sliding\\s+(?:glass\\s+)?doors|doors\\s+(?:leading|opening)\\s+(?:to|onto)|access\\s+to\\s+(?:the\\s+)?(?:rear\\s+)?garden)\\b"
        + "|\\b(?:french\\s+doors|patio\\s+doors|bi-?fold(?:\\s+doors)?|sliding\\s+(?:glass\\s+)?doors)\\b[^.;\\n]{0,50}\\b(?:kitchen|dining|diner)\\b)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern EXTENSION_EVIDENCE_PATTERN = Pattern.compile(
        "\\b(?:extension|extend\\s+outward|scope\\s+to\\s+extend|potential\\s+to\\s+extend|generous\\s+plot|corner\\s+plot|substantial\\s+plot|large\\s+rear\\s+garden|spacious\\s+rear\\s+garden|rear\\s+outward\\s+extension\\s+is\\s+feasible)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DRIVEWAY_OR_PARKING_EVIDENCE_PATTERN = Pattern.compile(
        "\\b(?:driveway|monoblock(?:\\s+drive)?|tarmac\\s+drive|paved\\s+drive(?:way)?|gravel\\s+drive(?:way)?|block[-\\s]+paved(?:\\s+drive(?:way)?)?|hardstanding|private\\s+drive|off[-\\s]+street\\s+parking|off[-\\s]+road\\s+parking|allocated\\s+parking|dedicated\\s+parking|private\\s+parking|residents?\\s+parking|allocated\\s+space|parking\\s+space|parking\\s+bay|parking\\s+for\\s+\\d+\\s+cars?|car\\s*port|garage)\\b",
        Pattern.CASE_INSENSITIVE
    );

    public ExtractedPropertyMetadata extract(String description) {
        String rawText = description == null ? "" : description;
        String lower = rawText.toLowerCase(Locale.ROOT);

        boolean wc = hasPositiveSignal(rawText, WC_PATTERN);
        boolean ensuite = hasPositiveSignal(rawText, ENSUITE_PATTERN);

        boolean loungeRear = lower.contains("rear lounge") || lower.contains("rear-facing lounge")
                || lower.contains("lounge to the rear") || lower.contains("lounge with french doors")
                || lower.contains("lounge with patio doors") || lower.contains("lounge with bi-fold")
                || lower.contains("living room with french doors") || lower.contains("family room to the rear");
        boolean hasPatioOrFrench = hasPositiveSignal(rawText, PATIO_FRENCH_PATTERN);

        boolean directLivingGarden = loungeRear || ((lower.contains("lounge") && !lower.contains("lounge to front") && !lower.contains("front-facing lounge")) && hasPatioOrFrench && !lower.contains("kitchen/dining area features") && !lower.contains("dining kitchen with french"));
        boolean partialKitchenGarden = !directLivingGarden && hasPatioOrFrench;

        boolean utility = hasPositiveSignal(rawText, UTILITY_PATTERN);

        String studySanitized = NON_RESIDENTIAL_OFFICE_PATTERN.matcher(rawText).replaceAll(" ");
        boolean study = hasPositiveSignal(studySanitized, STUDY_WORD_PATTERN);

        boolean enclosed = hasPositiveSignal(rawText, ENCLOSED_GARDEN_PATTERN);
        boolean extensionPotential = hasPositiveSignal(rawText, EXTENSION_POTENTIAL_PATTERN);

        String orientation = extractGardenOrientation(rawText);

        boolean needsRenovation = hasPositiveSignal(rawText, RENOVATION_NEEDED_PATTERN);
        boolean walkInModern = !needsRenovation && hasPositiveSignal(rawText, WALKIN_CONDITION_PATTERN);

        Double estimatedPlotAcres = extractPlotAcres(rawText);
        boolean substantialOutdoor = hasPositiveSignal(rawText, SUBSTANTIAL_LAND_PATTERN);
        boolean isGated = hasPositiveSignal(rawText, GATED_PROPERTY_PATTERN);
        boolean hasOutbuildings = hasPositiveSignal(rawText, OUTBUILDINGS_PATTERN);
        boolean hasWoodStove = hasPositiveSignal(rawText, WOOD_STOVE_AGA_PATTERN);
        String landSizeCategory = deriveLandSizeCategory(estimatedPlotAcres, substantialOutdoor, null);
        String settingPrivacy = deriveSettingPrivacy(rawText, null);
        String ruralUtilitiesNote = extractRuralUtilitiesNote(rawText);

        List<String> highlights = new ArrayList<>();
        if (lower.contains("cul-de-sac") || lower.contains("cul de sac")) highlights.add("Quiet cul-de-sac setting");
        if (estimatedPlotAcres != null && estimatedPlotAcres >= 0.25) {
            highlights.add(String.format(Locale.ROOT, "Substantial land (~%.2f acres)", estimatedPlotAcres).replace(".00 acres", " acres"));
        } else if (substantialOutdoor) {
            highlights.add("Extensive grounds / plenty of outdoor space");
        }
        if (isGated) highlights.add("Gated entrance / private gates");
        if ("Secluded / Rural".equals(settingPrivacy)) highlights.add("Secluded rural setting");
        if (hasOutbuildings) highlights.add("Outbuildings / stables / workshop");
        if (hasWoodStove) highlights.add("Wood-burning stove / Aga");
        if (orientation.startsWith("South") || hasPositiveSignal(rawText, SOUTH_GARDEN_PATTERN)) {
            highlights.add("South-facing / sunny rear garden");
        }
        if (walkInModern) highlights.add("Walk-in modern condition");
        if (hasPatioOrFrench) highlights.add("Patio / French doors to rear garden");
        if (utility) highlights.add("Dedicated utility room");
        if (study) highlights.add("Dedicated home office / study");
        if (hasPositiveSignal(rawText, SOLAR_PATTERN)) highlights.add("Solar panels installed");
        if (hasPositiveSignal(rawText, DRIVEWAY_GENERAL_PATTERN)) highlights.add("Private driveway");
        if (hasPositiveSignal(rawText, EV_CHARGER_PATTERN)) highlights.add("EV charger installed");
        if (lower.contains("fitted wardrobe") || lower.contains("built-in wardrobe") || lower.contains("integrated wardrobe") || lower.contains("sliding wardrobe") || lower.contains("fitted robe")) highlights.add("Fitted / built-in wardrobes");
        if (lower.contains("under-stairs") || lower.contains("under stairs") || lower.contains("storage cupboard") || lower.contains("walk-in cupboard")) highlights.add("Under-stairs / integrated storage cupboard");
        if (lower.contains("pantry") || lower.contains("larder")) highlights.add("Pantry / larder storage");
        if (lower.contains("eaves storage") || lower.contains("floored attic") || lower.contains("floored loft") || lower.contains("loft storage")) highlights.add("Floored attic / eaves storage");

        String sightline = directLivingGarden
            ? "Direct (Watch kids from sofa)"
            : (partialKitchenGarden ? "Partial via Kitchen/Diner patio doors" : "Standard window view");

        String garageType = extractGarageType(rawText);
        Integer drivewayCapacity = extractDrivewayCapacity(rawText);

        // Parse EPC safely against original-cased text (while accepting explicit "Band b" / ": c" with separator)
        Matcher epcMatcher = EPC_EXTRACT_GROUP.matcher(rawText);
        String epcRating = null;
        while (epcMatcher.find()) {
            if (!isNegatedMatch(rawText, epcMatcher.start())) {
                epcRating = epcMatcher.group(1).toUpperCase(Locale.ROOT);
                break;
            }
        }
        if (epcRating == null) {
            Matcher lowerExplicit = LOWER_EXPLICIT_EPC_PATTERN.matcher(rawText);
            while (lowerExplicit.find()) {
                if (!isNegatedMatch(rawText, lowerExplicit.start())) {
                    epcRating = lowerExplicit.group(1).toUpperCase(Locale.ROOT);
                    break;
                }
            }
        }

        String heatingType = null;
        if (hasPositiveSignal(rawText, GAS_HEATING_PATTERN)) {
            heatingType = "Gas Central Heating";
        } else if (hasPositiveSignal(rawText, HEAT_PUMP_PATTERN)) {
            heatingType = "Air Source Heat Pump";
        } else if (hasPositiveSignal(rawText, OIL_HEATING_PATTERN)) {
            heatingType = "Oil Central Heating";
        } else if (hasPositiveSignal(rawText, LPG_HEATING_PATTERN)) {
            heatingType = "LPG Heating";
        } else if (hasPositiveSignal(rawText, BIOMASS_HEATING_PATTERN)) {
            heatingType = "Biomass Heating";
        } else if (hasPositiveSignal(rawText, ELECTRIC_HEATING_PATTERN)) {
            heatingType = "Electric";
        } else if (hasPositiveSignal(rawText, DISTRICT_HEATING_PATTERN)) {
            heatingType = "District Heating";
        }

        String condition = needsRenovation
            ? "Needs Renovation"
            : (walkInModern ? "Walk-in / Modern" : "Good / Minor Cosmetic");

        return new ExtractedPropertyMetadata(
            wc,
            ensuite,
            (wc && ensuite) ? 3 : (ensuite || wc ? 2 : 1),
            directLivingGarden ? "Rear" : "Front",
            directLivingGarden,
            sightline,
            lower.contains("kitchen/dining") || lower.contains("kitchen/diner") || lower.contains("dining kitchen")
                ? "Open-plan Kitchen/Diner" : "Fitted Kitchen",
            extensionPotential,
            utility,
            study,
            garageType,
            enclosed,
            orientation,
            drivewayCapacity,
            condition,
            epcRating,
            heatingType,
            highlights,
            estimatedPlotAcres,
            landSizeCategory,
            settingPrivacy,
            hasOutbuildings,
            isGated,
            hasWoodStove,
            ruralUtilitiesNote
        );
    }

    private static String extractGarageType(String text) {
        if (hasPositiveSignal(text, INTEGRAL_GARAGE_PATTERN)) {
            return "Integral";
        }
        if (hasPositiveSignal(text, DETACHED_GARAGE_PATTERN)) {
            return "Detached";
        }
        if (hasPositiveSignal(text, ATTACHED_GARAGE_PATTERN)) {
            return "Attached";
        }
        if (hasPositiveSignal(text, DOUBLE_GARAGE_PATTERN)) {
            return "Double";
        }
        if (hasPositiveSignal(text, TANDEM_GARAGE_PATTERN)) {
            return "Tandem";
        }
        if (hasPositiveSignal(text, SINGLE_GARAGE_PATTERN)) {
            return "Single";
        }
        if (hasPositiveSignal(text, GARAGE_CONVERSION_PATTERN)) {
            return "Converted";
        }
        // Strip conversion mentions before checking bare "garage" so "garage conversion" isn't re-matched as an active garage
        String withoutConversions = GARAGE_CONVERSION_PATTERN.matcher(text).replaceAll(" ");
        if (hasPositiveSignal(withoutConversions, GARAGE_WORD_PATTERN)) {
            return "Single";
        }
        return "None";
    }

    private static Integer extractDrivewayCapacity(String text) {
        if (hasPositiveSignal(text, DRIVEWAY_4_PATTERN)) {
            return 4;
        }
        if (hasPositiveSignal(text, DRIVEWAY_3_PATTERN)) {
            return 3;
        }
        if (hasPositiveSignal(text, DRIVEWAY_2_PATTERN)) {
            return 2;
        }
        if (hasPositiveSignal(text, DRIVEWAY_GENERAL_PATTERN)) {
            return 1;
        }
        return null;
    }

    private static String extractGardenOrientation(String text) {
        if (hasPositiveSignal(text, ORIENT_SW_PATTERN)) {
            return "South-West";
        }
        if (hasPositiveSignal(text, ORIENT_SE_PATTERN)) {
            return "South-East";
        }
        if (hasPositiveSignal(text, SOUTH_GARDEN_PATTERN)) {
            return "South";
        }
        if (hasPositiveSignal(text, ORIENT_NW_PATTERN)) {
            return "North-West";
        }
        if (hasPositiveSignal(text, ORIENT_NE_PATTERN)) {
            return "North-East";
        }
        if (hasPositiveSignal(text, ORIENT_W_PATTERN)) {
            return "West";
        }
        if (hasPositiveSignal(text, ORIENT_E_PATTERN)) {
            return "East";
        }
        if (hasPositiveSignal(text, ORIENT_N_PATTERN)) {
            return "North";
        }
        return "Unknown";
    }

    private static boolean hasPositiveSignal(String text, Pattern pattern) {
        if (text == null || text.isBlank()) {
            return false;
        }
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            if (!isNegatedMatch(text, m.start())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNegatedMatch(String text, int matchStart) {
        int lookbackStart = Math.max(0, matchStart - 48);
        String prefix = text.substring(lookbackStart, matchStart);
        // Cut at last clause separator so negations in prior clauses/sentences don't bleed through
        int lastStop = Math.max(
            Math.max(prefix.lastIndexOf('.'), prefix.lastIndexOf(';')),
            Math.max(prefix.lastIndexOf(','), Math.max(prefix.lastIndexOf('\n'), prefix.lastIndexOf('\r')))
        );
        if (lastStop >= 0) {
            prefix = prefix.substring(lastStop + 1);
        }
        return DIRECT_NEGATION_PATTERN.matcher(prefix).find()
            || OR_LIST_NEGATION_PATTERN.matcher(prefix).find()
            || prefix.trim().toLowerCase(Locale.ROOT).matches("^(?:.*\\s+)?(?:no|not|without|lacks|lacking|none|neither)$");
    }

    /**
     * Extracts only the raw floorplan and per-photo vision notes from a stored {@code llm_response_log},
     * stripping the synthesized JSON section so reconciliation checks never self-match JSON keys.
     */
    public static String extractPreJsonVisionNotes(String llmResponseLog) {
        if (llmResponseLog == null || llmResponseLog.isBlank()) {
            return "";
        }
        int cutIdx = llmResponseLog.length();
        for (String marker : new String[]{
            "=== FINAL SYNTHESIZED LLM JSON",
            "=== FINAL JSON",
            "=== ARCHITECTURAL REASONING",
            "=== JSON SYNTHESIS FALLBACK"
        }) {
            int idx = llmResponseLog.indexOf(marker);
            if (idx >= 0 && idx < cutIdx) {
                cutIdx = idx;
            }
        }
        return llmResponseLog.substring(0, cutIdx).trim();
    }

    /**
     * Deterministically verifies LLM-synthesized boolean/count flags against listing text and pre-JSON vision notes,
     * curbing small-model boolean hallucinations (e.g. marking hasMasterEnsuite=true from a family bathroom).
     */
    public ExtractedPropertyMetadata reconcileLlmMetadata(
            ExtractedPropertyMetadata llmMeta,
            String rawDescription,
            String visionNotesText) {
        if (llmMeta == null) {
            return null;
        }
        String combined = (rawDescription != null ? rawDescription : "")
            + "\n"
            + (visionNotesText != null ? visionNotesText : "");
        if (combined.isBlank()) {
            return llmMeta;
        }

        boolean strongWcEvidence = hasPositiveEvidence(combined, WC_PATTERN) || hasPositiveDownstairsHallWc(combined);
        boolean wc = Boolean.TRUE.equals(llmMeta.hasDownstairsWc())
            ? strongWcEvidence
            : hasPositiveEvidence(rawDescription, WC_PATTERN);

        boolean ensuite = Boolean.TRUE.equals(llmMeta.hasMasterEnsuite())
            && hasPositiveEvidence(combined, ENSUITE_EVIDENCE_PATTERN);

        boolean directLivingGarden = Boolean.TRUE.equals(llmMeta.directGardenAccessFromLiving())
            && hasDirectLivingGardenEvidence(combined);

        String sightline = llmMeta.gardenSightlineFromSofa();
        if (!directLivingGarden && (Boolean.TRUE.equals(llmMeta.directGardenAccessFromLiving())
                || sightline == null
                || sightline.toLowerCase(Locale.ROOT).startsWith("direct"))) {
            boolean hasKitchenGardenDoors = hasPositiveEvidence(combined, KITCHEN_GARDEN_DOORS_PATTERN);
            sightline = hasKitchenGardenDoors ? "Partial via Kitchen/Diner" : "None";
        }

        String kitchenLayoutLower = llmMeta.kitchenLayout() != null
            ? llmMeta.kitchenLayout().toLowerCase(Locale.ROOT)
            : "";
        boolean kitchenAtFrontOnly = kitchenLayoutLower.contains("front") && !kitchenLayoutLower.contains("rear");
        boolean extensionPotential = Boolean.TRUE.equals(llmMeta.kitchenExtensionPotentialToRear())
            && !kitchenAtFrontOnly
            && hasPositiveEvidence(combined, EXTENSION_EVIDENCE_PATTERN);

        Integer drivewayCapacity = llmMeta.drivewayCarCapacity();
        String parkingEvidenceText = GARAGE_CONVERSION_PATTERN.matcher(combined).replaceAll(" ");
        if (drivewayCapacity != null && drivewayCapacity > 0
                && !hasPositiveEvidence(parkingEvidenceText, DRIVEWAY_OR_PARKING_EVIDENCE_PATTERN)) {
            drivewayCapacity = 0;
        }

        boolean utility = Boolean.TRUE.equals(llmMeta.hasUtilityRoom())
            && hasPositiveEvidence(combined, UTILITY_PATTERN);

        String studySanitized = NON_RESIDENTIAL_OFFICE_PATTERN.matcher(combined).replaceAll(" ");
        boolean study = Boolean.TRUE.equals(llmMeta.hasDedicatedStudyOrOffice())
            && hasPositiveEvidence(studySanitized, STUDY_RECONCILE_PATTERN);

        int downgradedBathFlags = (Boolean.TRUE.equals(llmMeta.hasDownstairsWc()) && !wc ? 1 : 0)
            + (Boolean.TRUE.equals(llmMeta.hasMasterEnsuite()) && !ensuite ? 1 : 0);
        int totalBathrooms = llmMeta.totalBathrooms() > 0
            ? Math.max(1, llmMeta.totalBathrooms() - downgradedBathFlags)
            : llmMeta.totalBathrooms();

        Double parsedAcres = extractPlotAcres(combined);
        Double finalAcres = parsedAcres != null ? parsedAcres : llmMeta.estimatedPlotAcres();
        if (finalAcres != null && (finalAcres < 0.05 || finalAcres > 500.0)) {
            finalAcres = null;
        }
        boolean substantialText = hasPositiveEvidence(combined, SUBSTANTIAL_LAND_PATTERN);
        String finalLandCategory = deriveLandSizeCategory(finalAcres, substantialText, llmMeta.landSizeCategory());
        String finalSettingPrivacy = deriveSettingPrivacy(combined, llmMeta.settingPrivacy());
        boolean finalOutbuildings = (Boolean.TRUE.equals(llmMeta.hasOutbuildingsOrLandUse()) && hasPositiveEvidence(combined, OUTBUILDINGS_PATTERN))
            || hasPositiveEvidence(rawDescription, OUTBUILDINGS_PATTERN);
        boolean finalGated = (Boolean.TRUE.equals(llmMeta.isGatedProperty()) && hasPositiveEvidence(combined, GATED_PROPERTY_PATTERN))
            || hasPositiveEvidence(rawDescription, GATED_PROPERTY_PATTERN);
        boolean finalWoodStove = (Boolean.TRUE.equals(llmMeta.hasWoodStoveOrAga()) && hasPositiveEvidence(combined, WOOD_STOVE_AGA_PATTERN))
            || hasPositiveEvidence(rawDescription, WOOD_STOVE_AGA_PATTERN);
        String heuristicNotes = extractRuralUtilitiesNote(combined);
        String finalRuralNote = !heuristicNotes.isBlank()
            ? heuristicNotes
            : (llmMeta.ruralUtilitiesNote() != null ? llmMeta.ruralUtilitiesNote().trim() : "");

        return new ExtractedPropertyMetadata(
            wc,
            ensuite,
            totalBathrooms,
            llmMeta.livingRoomLocation(),
            directLivingGarden,
            sightline,
            llmMeta.kitchenLayout(),
            extensionPotential,
            utility,
            study,
            llmMeta.garageType(),
            llmMeta.gardenEnclosedForKids(),
            llmMeta.gardenOrientation(),
            drivewayCapacity,
            llmMeta.interiorCondition(),
            normalizeEpcRating(llmMeta.epcRating(), combined),
            llmMeta.heatingType(),
            llmMeta.extractedHighlights(),
            finalAcres,
            finalLandCategory,
            finalSettingPrivacy,
            finalOutbuildings,
            finalGated,
            finalWoodStove,
            finalRuralNote
        );
    }

    /**
     * Deterministically backfills rural land, outdoor space, gated privacy, outbuildings, and wood-stove signals
     * for legacy stored metadata_json entries that predate V12 without requiring an LLM re-scan.
     */
    public ExtractedPropertyMetadata enrichLegacyRuralFields(
            ExtractedPropertyMetadata existing,
            String rawDescription,
            String title,
            String propertyType) {
        if (existing == null) {
            return extract((title != null ? title + " " : "") + (rawDescription != null ? rawDescription : ""));
        }
        if (existing.landSizeCategory() != null && !existing.landSizeCategory().isBlank()
                && existing.settingPrivacy() != null && !existing.settingPrivacy().isBlank()) {
            return existing;
        }
        String combined = ((title != null ? title : "") + "\n" + (rawDescription != null ? rawDescription : "")).trim();
        Double acres = existing.estimatedPlotAcres() != null ? existing.estimatedPlotAcres() : extractPlotAcres(combined);
        boolean substantial = hasPositiveSignal(combined, SUBSTANTIAL_LAND_PATTERN);
        String landCat = (existing.landSizeCategory() != null && !existing.landSizeCategory().isBlank())
            ? existing.landSizeCategory()
            : deriveLandSizeCategory(acres, substantial, propertyType);
        String privacy = (existing.settingPrivacy() != null && !existing.settingPrivacy().isBlank())
            ? existing.settingPrivacy()
            : deriveSettingPrivacy(combined, propertyType);
        boolean outbuildings = Boolean.TRUE.equals(existing.hasOutbuildingsOrLandUse()) || hasPositiveSignal(combined, OUTBUILDINGS_PATTERN);
        boolean gated = Boolean.TRUE.equals(existing.isGatedProperty()) || hasPositiveSignal(combined, GATED_PROPERTY_PATTERN);
        boolean woodStove = Boolean.TRUE.equals(existing.hasWoodStoveOrAga()) || hasPositiveSignal(combined, WOOD_STOVE_AGA_PATTERN);
        String utilNote = (existing.ruralUtilitiesNote() != null && !existing.ruralUtilitiesNote().isBlank())
            ? existing.ruralUtilitiesNote()
            : extractRuralUtilitiesNote(combined);

        return new ExtractedPropertyMetadata(
            existing.hasDownstairsWc(),
            existing.hasMasterEnsuite(),
            existing.totalBathrooms(),
            existing.livingRoomLocation(),
            existing.directGardenAccessFromLiving(),
            existing.gardenSightlineFromSofa(),
            existing.kitchenLayout(),
            existing.kitchenExtensionPotentialToRear(),
            existing.hasUtilityRoom(),
            existing.hasDedicatedStudyOrOffice(),
            existing.garageType(),
            existing.gardenEnclosedForKids(),
            existing.gardenOrientation(),
            existing.drivewayCarCapacity(),
            existing.interiorCondition(),
            existing.epcRating(),
            existing.heatingType(),
            existing.extractedHighlights(),
            acres,
            landCat,
            privacy,
            outbuildings,
            gated,
            woodStove,
            utilNote
        );
    }

    public static Double extractPlotAcres(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Double bestAcres = null;
        Matcher mAcres = ACRES_NUMERIC_PATTERN.matcher(text);
        while (mAcres.find()) {
            if (isNegatedMatch(text, mAcres.start())) continue;
            try {
                double val = Double.parseDouble(mAcres.group(1));
                if (val >= 0.05 && val <= 500.0) {
                    bestAcres = bestAcres == null ? val : Math.max(bestAcres, val);
                }
            } catch (NumberFormatException ignored) {}
        }
        Matcher mHectares = HECTARES_NUMERIC_PATTERN.matcher(text);
        while (mHectares.find()) {
            if (isNegatedMatch(text, mHectares.start())) continue;
            try {
                double ha = Double.parseDouble(mHectares.group(1));
                double acres = Math.round(ha * 2.471 * 100.0) / 100.0;
                if (acres >= 0.05 && acres <= 500.0) {
                    bestAcres = bestAcres == null ? acres : Math.max(bestAcres, acres);
                }
            } catch (NumberFormatException ignored) {}
        }
        if (bestAcres == null) {
            Matcher mFrac = FRACTIONAL_ACRE_PATTERN.matcher(text);
            while (mFrac.find()) {
                if (isNegatedMatch(text, mFrac.start())) continue;
                String word = mFrac.group(1).toLowerCase(Locale.ROOT);
                double val = switch (word) {
                    case "half" -> 0.5;
                    case "quarter" -> 0.25;
                    case "third" -> 0.33;
                    default -> 0.0;
                };
                if (val > 0.0) {
                    bestAcres = bestAcres == null ? val : Math.max(bestAcres, val);
                }
            }
        }
        return bestAcres;
    }

    public static String deriveLandSizeCategory(Double acres, boolean substantialSignals, String hintOrPropertyType) {
        if (acres != null) {
            if (acres >= 2.0) return "Extensive (2+ acres)";
            if (acres >= 0.5) return "Large (0.5-2 acres)";
            if (acres >= 0.2) return "Generous Plot / Outdoor Space";
        }
        if (substantialSignals) {
            return "Generous Plot / Outdoor Space";
        }
        if (hintOrPropertyType != null) {
            String h = hintOrPropertyType.toLowerCase(Locale.ROOT);
            if (h.contains("extensive (2+")) return "Extensive (2+ acres)";
            if (h.contains("large (0.5")) return "Large (0.5-2 acres)";
            if (h.contains("generous plot") || h.contains("outdoor space")) return "Generous Plot / Outdoor Space";
            if (h.contains("flat") || h.contains("apartment") || h.contains("communal")) return "Communal / None";
            if (h.contains("farmhouse")) return "Generous Plot / Outdoor Space";
        }
        return "Standard Garden";
    }

    public static String deriveSettingPrivacy(String text, String hintOrPropertyType) {
        if (hasPositiveSignal(text, SECLUDED_RURAL_PATTERN)) {
            return "Secluded / Rural";
        }
        if (hasPositiveSignal(text, SEMI_RURAL_PATTERN)) {
            return "Semi-Rural / Village Edge";
        }
        if (hintOrPropertyType != null) {
            String h = hintOrPropertyType.toLowerCase(Locale.ROOT);
            if (h.contains("secluded")) return "Secluded / Rural";
            if (h.contains("semi-rural") || h.contains("cottage")) return "Semi-Rural / Village Edge";
            if (h.contains("farmhouse")) return "Secluded / Rural";
            if (h.contains("quiet residential")) return "Quiet Residential";
        }
        String lower = text != null ? text.toLowerCase(Locale.ROOT) : "";
        if (lower.contains("quiet") || lower.contains("cul-de-sac") || lower.contains("private garden")) {
            return "Quiet Residential";
        }
        return "Suburban / Urban";
    }

    public static String extractRuralUtilitiesNote(String text) {
        if (text == null || text.isBlank()) return "";
        Set<String> parts = new LinkedHashSet<>();
        if (hasPositiveSignal(text, OIL_HEATING_PATTERN)) parts.add("Oil CH");
        if (hasPositiveSignal(text, HEAT_PUMP_PATTERN)) parts.add("Heat pump");
        if (hasPositiveSignal(text, LPG_HEATING_PATTERN)) parts.add("LPG");
        if (hasPositiveSignal(text, BIOMASS_HEATING_PATTERN)) parts.add("Biomass");
        if (hasPositiveSignal(text, SEPTIC_TANK_PATTERN)) parts.add("Septic tank");
        if (hasPositiveSignal(text, PRIVATE_WATER_PATTERN)) parts.add("Private water");
        if (hasPositiveSignal(text, RURAL_BROADBAND_PATTERN)) parts.add("Fibre / Starlink");
        return String.join(" • ", parts);
    }

    public static boolean isSubstantialLand(ExtractedPropertyMetadata meta, String propertyType) {
        if (meta == null) return false;
        if (meta.estimatedPlotAcres() != null && meta.estimatedPlotAcres() >= 0.25) {
            return true;
        }
        String cat = meta.landSizeCategory() != null ? meta.landSizeCategory().toLowerCase(Locale.ROOT) : "";
        if (cat.contains("extensive") || cat.contains("large") || cat.contains("generous plot") || cat.contains("outdoor space")) {
            return true;
        }
        if (Boolean.TRUE.equals(meta.hasOutbuildingsOrLandUse())) {
            return true;
        }
        return propertyType != null && "farmhouse".equalsIgnoreCase(propertyType.trim());
    }

    public static String toRuralSettingTier(String settingPrivacy) {
        if (settingPrivacy == null || settingPrivacy.isBlank()) return "UNKNOWN";
        String lower = settingPrivacy.toLowerCase(Locale.ROOT);
        if (lower.contains("secluded")) return "SECLUDED_RURAL";
        if (lower.contains("semi-rural") || lower.contains("village")) return "SEMI_RURAL";
        if (lower.contains("quiet")) return "QUIET_RESIDENTIAL";
        return "SUBURBAN_URBAN";
    }

    public static String normalizeEpcRating(String rawEpc, String fallbackEvidenceText) {
        if (rawEpc != null && !rawEpc.isBlank()) {
            String cleaned = rawEpc.trim().toUpperCase(Locale.ROOT)
                .replaceAll("^(?:(?:EPC|ENERGY\\s+RATING|ENERGY\\s+BAND|ENERGY\\s+PERFORMANCE|RATING|BAND|GRADE)\\s*[:\\-–]?\\s*)+", "")
                .trim();
            if (cleaned.matches("^[A-G]$")) {
                return cleaned;
            }
        }
        if (fallbackEvidenceText != null && !fallbackEvidenceText.isBlank()) {
            Matcher epcMatcher = EPC_EXTRACT_GROUP.matcher(fallbackEvidenceText);
            while (epcMatcher.find()) {
                if (!isNegatedMatch(fallbackEvidenceText, epcMatcher.start())) {
                    return epcMatcher.group(1).toUpperCase(Locale.ROOT);
                }
            }
            Matcher lowerExplicit = LOWER_EXPLICIT_EPC_PATTERN.matcher(fallbackEvidenceText);
            while (lowerExplicit.find()) {
                if (!isNegatedMatch(fallbackEvidenceText, lowerExplicit.start())) {
                    return lowerExplicit.group(1).toUpperCase(Locale.ROOT);
                }
            }
        }
        return "Unknown";
    }

    private static boolean hasPositiveDownstairsHallWc(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        Matcher m = DOWNSTAIRS_WC_HALL_PATTERN.matcher(text);
        while (m.find()) {
            String snippet = m.group().toLowerCase(Locale.ROOT);
            if (!snippet.contains("bathroom") && !snippet.contains("shower room")
                    && !isNegatedMatch(text, m.start()) && !hasTrailingAbsence(text, m.end())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDirectLivingGardenEvidence(String text) {
        if (hasPositiveEvidence(text, LIVING_GARDEN_DOORS_PATTERN)) {
            return true;
        }
        if (!hasPositiveEvidence(text, GARDEN_DOOR_EVIDENCE_PATTERN)) {
            return false;
        }
        // Generic French/patio/bi-fold doors exist; treat as direct from living unless text assigns garden access exclusively to kitchen/hall
        return !hasPositiveEvidence(text, KITCHEN_GARDEN_DOORS_PATTERN)
            && !text.toLowerCase(Locale.ROOT).contains("hall allows for access to the private rear garden");
    }

    private static boolean hasPositiveEvidence(String text, Pattern pattern) {
        if (text == null || text.isBlank()) {
            return false;
        }
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            if (!isNegatedMatch(text, m.start()) && !hasTrailingAbsence(text, m.end())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasTrailingAbsence(String text, int matchEnd) {
        int lookaheadEnd = Math.min(text.length(), matchEnd + 55);
        String suffix = text.substring(matchEnd, lookaheadEnd);
        int stopIdx = suffix.length();
        for (char c : new char[]{'.', ';', '\n', '\r'}) {
            int idx = suffix.indexOf(c);
            if (idx >= 0 && idx < stopIdx) {
                stopIdx = idx;
            }
        }
        suffix = suffix.substring(0, stopIdx);
        return TRAILING_ABSENCE_PATTERN.matcher(suffix).find();
    }
}
