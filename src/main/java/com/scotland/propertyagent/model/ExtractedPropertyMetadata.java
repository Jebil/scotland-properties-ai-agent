package com.scotland.propertyagent.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Exhaustive property metadata schema populated ONCE per listing by the Vision + Text LLM Agent.
 * Stored as JSON in the local database so any future criteria can be queried without re-scraping.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ExtractedPropertyMetadata(
    Boolean hasDownstairsWc,
    Boolean hasMasterEnsuite,
    Integer totalBathrooms,
    String livingRoomLocation,              // "Rear", "Front", "Through-Lounge"
    Boolean directGardenAccessFromLiving,   // True if patio/French/bi-fold doors open from living/family room to garden
    String gardenSightlineFromSofa,         // "Direct (Watch kids from sofa)", "Partial via Kitchen/Diner", "None"
    String kitchenLayout,                   // "Open-plan Kitchen/Diner", "Separate Rear Kitchen", "Galley"
    Boolean kitchenExtensionPotentialToRear,// True if plot allows extending kitchen outward into garden
    Boolean hasUtilityRoom,
    Boolean hasDedicatedStudyOrOffice,
    String garageType,                      // "Integral", "Detached", "Converted", "None"
    Boolean gardenEnclosedForKids,          // True if fenced/walled flat lawn suitable for young children
    String gardenOrientation,               // "South", "South-West", "West", "East", "North", "Unknown"
    Integer drivewayCarCapacity,
    String interiorCondition,               // "Walk-in / Modern", "Good / Minor Cosmetic", "Needs Renovation"
    String epcRating,
    String heatingType,
    List<String> extractedHighlights,       // Raw selling points used to populate dynamic UI suggestion chips
    Double estimatedPlotAcres,              // Parsed plot acreage (hectares converted * 2.471), null if unstated
    String landSizeCategory,                // "Extensive (2+ acres)", "Large (0.5-2 acres)", "Generous Plot / Outdoor Space", "Standard Garden", "Communal / None", "Unknown"
    String settingPrivacy,                  // "Secluded / Rural", "Semi-Rural / Village Edge", "Quiet Residential", "Suburban / Urban", "Unknown"
    Boolean hasOutbuildingsOrLandUse,       // True if barn, stables, steading, paddock, workshop, or annexe present
    Boolean isGatedProperty,                // True if electric gates, gated entrance/driveway, or private gates present
    Boolean hasWoodStoveOrAga,              // True if wood-burning stove, log burner, multi-fuel stove, or Aga/Rayburn
    String ruralUtilitiesNote               // e.g. "Oil CH • Septic tank • Private lane"
) {
    /** Normalizes nullable LLM/JSON fields so downstream unboxing can never throw NullPointerException. */
    public ExtractedPropertyMetadata {
        if (hasDownstairsWc == null) hasDownstairsWc = Boolean.FALSE;
        if (hasMasterEnsuite == null) hasMasterEnsuite = Boolean.FALSE;
        if (totalBathrooms == null) totalBathrooms = 1;
        if (directGardenAccessFromLiving == null) directGardenAccessFromLiving = Boolean.FALSE;
        if (kitchenExtensionPotentialToRear == null) kitchenExtensionPotentialToRear = Boolean.FALSE;
        if (hasUtilityRoom == null) hasUtilityRoom = Boolean.FALSE;
        if (hasDedicatedStudyOrOffice == null) hasDedicatedStudyOrOffice = Boolean.FALSE;
        if (gardenEnclosedForKids == null) gardenEnclosedForKids = Boolean.FALSE;
        if (extractedHighlights == null) extractedHighlights = List.of();
        if (hasOutbuildingsOrLandUse == null) hasOutbuildingsOrLandUse = Boolean.FALSE;
        if (isGatedProperty == null) isGatedProperty = Boolean.FALSE;
        if (hasWoodStoveOrAga == null) hasWoodStoveOrAga = Boolean.FALSE;
        if (ruralUtilitiesNote == null) ruralUtilitiesNote = "";
    }

    /**
     * Backward-compatible 18-arg constructor for existing callers and legacy JSON/tests.
     */
    public ExtractedPropertyMetadata(
            Boolean hasDownstairsWc,
            Boolean hasMasterEnsuite,
            Integer totalBathrooms,
            String livingRoomLocation,
            Boolean directGardenAccessFromLiving,
            String gardenSightlineFromSofa,
            String kitchenLayout,
            Boolean kitchenExtensionPotentialToRear,
            Boolean hasUtilityRoom,
            Boolean hasDedicatedStudyOrOffice,
            String garageType,
            Boolean gardenEnclosedForKids,
            String gardenOrientation,
            Integer drivewayCarCapacity,
            String interiorCondition,
            String epcRating,
            String heatingType,
            List<String> extractedHighlights) {
        this(
            hasDownstairsWc, hasMasterEnsuite, totalBathrooms, livingRoomLocation,
            directGardenAccessFromLiving, gardenSightlineFromSofa, kitchenLayout,
            kitchenExtensionPotentialToRear, hasUtilityRoom, hasDedicatedStudyOrOffice,
            garageType, gardenEnclosedForKids, gardenOrientation, drivewayCarCapacity,
            interiorCondition, epcRating, heatingType, extractedHighlights,
            null, null, null, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, ""
        );
    }
}
