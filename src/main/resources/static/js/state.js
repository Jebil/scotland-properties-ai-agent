/**
 * Shared frontend state factories and constants for Scotland Properties (REF-06, SIMP-05, Phase 3).
 */
window.PropertyAgentState = (function () {
    const ALL_PROPERTY_TYPES = ['Detached', 'Cottage', 'Farmhouse', 'Bungalow', 'Semi-Detached', 'Terraced', 'Flat'];
    const COMMUTER_DEFAULT_PROPERTY_TYPES = ['Detached', 'Semi-Detached', 'Bungalow'];
    const RURAL_DEFAULT_PROPERTY_TYPES = ['Detached', 'Cottage', 'Farmhouse', 'Bungalow'];

    const ALL_TRANSPORT_MODES = [
        { id: 'Train', label: '🚆 Train' },
        { id: 'Subway', label: '🚇 Subway' },
        { id: 'Bus', label: '🚌 Bus' }
    ];

    const VIEWING_STATUS_OPTIONS = [
        { id: 'NONE', label: 'No Viewing Yet' },
        { id: 'BOOKED', label: '📅 Viewing Booked' },
        { id: 'VISITED', label: '✅ Visited' },
        { id: 'OFFER_PLACED', label: '📝 Offer Placed' }
    ];

    function createInitialCriteria() {
        return [
            { rule: 'Public transport (Train/Subway/Bus) to target <= 25 mins', priority: 'MUST_HAVE' },
            { rule: 'High frequency public transport (>= 6 services/hr)', priority: 'HIGH' },
            { rule: 'Nearest station has Free Park & Ride', priority: 'HIGH' },
            { rule: 'Dedicated off-street parking or private driveway', priority: 'HIGH' },
            { rule: 'Downstairs WC present on ground floor', priority: 'MUST_HAVE' },
            { rule: 'Master bedroom has attached en-suite', priority: 'HIGH' },
            { rule: 'Living room direct access & sightline to garden', priority: 'HIGH' },
            { rule: 'Plot allows outward rear kitchen extension into garden', priority: 'MEDIUM' }
        ];
    }

    function createResetCriteria() {
        return createInitialCriteria();
    }

    function createRuralCriteria() {
        return [
            { rule: 'Substantial land or plenty of outdoor space (>= 0.5 acres / extensive grounds)', priority: 'MUST_HAVE' },
            { rule: 'Secluded / quiet rural setting with countryside views', priority: 'HIGH' },
            { rule: 'Gated entrance or private walled grounds', priority: 'MEDIUM' },
            { rule: 'Outbuildings, barn, stables or workshop', priority: 'MEDIUM' },
            { rule: 'Private driveway for 2+ cars', priority: 'HIGH' },
            { rule: 'Wood-burning stove / log burner or Aga', priority: 'NICE_TO_HAVE' },
            { rule: 'Dedicated home office / study', priority: 'MEDIUM' }
        ];
    }

    /**
     * SIMP-05: Single canonical scrapeJob factory preventing field drift between initialization and DB reset.
     */
    function createDefaultScrapeJob(overrides) {
        return Object.assign({
            running: false,
            accepted: true,
            jobType: 'IDLE',
            state: 'IDLE',
            targetCenter: 'Glasgow Central',
            targetRadiusMiles: 15.0,
            currentCorridor: '',
            corridorsCompleted: 0,
            corridorsTotal: 0,
            currentPage: 0,
            currentCorridorMaxPages: 0,
            totalPagesFetched: 0,
            currentListingId: '',
            currentListingAddress: '',
            currentStep: '',
            currentImageIndex: 0,
            currentImageTotal: 0,
            newlyIndexedCount: 0,
            skippedExistingCount: 0,
            priceChangesDetectedCount: 0,
            failedItemCount: 0,
            totalIndexedCount: 0,
            startedAt: '',
            finishedAt: '',
            elapsedSeconds: 0,
            statusMessage: '',
            lastScrapedCenter: '',
            lastScrapedRadiusMiles: 0,
            lastScrapedMaxPrice: 0,
            lastScrapedMinBedrooms: 0,
            lastScrapedPropertyTypes: []
        }, overrides || {});
    }

    function createDefaultQueueStats(overrides) {
        return Object.assign({
            queued: 0,
            inProgress: 0,
            completed: 0,
            failed: 0
        }, overrides || {});
    }

    function createDefaultCurrentUser(overrides) {
        return Object.assign({
            userId: 'local-admin',
            email: 'local-admin@localhost',
            displayName: 'Local Admin',
            role: 'ADMIN',
            authMode: 'LOCAL_DEV'
        }, overrides || {});
    }

    function createDefaultScrapeJobsSnapshot(overrides) {
        return Object.assign({
            activeJob: null,
            queuedJobs: [],
            queuedCount: 0,
            myJob: null,
            recentCompleted: []
        }, overrides || {});
    }

    function createDefaultCoverageStatus(overrides) {
        return Object.assign({
            covered: false,
            coveredAt: null,
            coveredByLabel: '',
            coveringJobId: null,
            userMaxRadiusMiles: 25.0,
            radiusExceedsUserLimit: false
        }, overrides || {});
    }

    function createInitialFilters() {
        return {
            portalProvider: 'rightmove',
            centerLocation: 'Glasgow Central',
            radiusMiles: 15.0,
            propertyTypes: ['Detached', 'Semi-Detached', 'Bungalow'],
            transportModes: ['Train', 'Subway', 'Bus'],
            minServicesPerHour: 2,
            maxPrice: 500000,
            minBedrooms: 1,
            maxDoorToCentralCommuteMins: 45,
            requireFreeStationParking: false,
            requireStepFreeCategoryA: false,
            bypassHardFilters: false,
            // FEAT-04: Partner B / Dual-Commuter Household
            secondCenterLocation: '',
            maxSecondCommuteMins: 45,
            secondTransportModes: ['Train', 'Subway', 'Bus'],
            // FEAT-01: Scottish Offers Over, Home Report LTV & LBTT Upfront Cash
            offersOverPremiumPct: null,
            depositPct: 15,
            firstTimeBuyer: false,
            additionalDwelling: false,
            maxUpfrontCashGbp: 0,
            // FEAT-05: Buyer Workflow Tab ("ALL", "SHORTLISTED", "HIDDEN")
            workflowFilter: 'ALL',
            // Quiet Life & Country mode ("COMMUTER" or "RURAL_QUIET")
            searchMode: 'COMMUTER',
            minPlotAcres: 0,
            requireSubstantialLand: false,
            requireGated: false,
            dynamicCriteria: createInitialCriteria()
        };
    }

    let activeUserId = 'local-admin';

    function setActiveUserId(userId) {
        activeUserId = (typeof userId === 'string' && userId.trim()) ? userId.trim() : 'local-admin';
        return activeUserId;
    }

    function scopedStorageKey(baseKey) {
        return activeUserId && activeUserId !== 'local-admin'
            ? (baseKey + ':' + activeUserId)
            : baseKey;
    }

    const CHAT_MESSAGES_STORAGE_KEY = 'scotland_properties_chat_messages_v1';
    const CHAT_DETAILS_STORAGE_KEY = 'scotland_properties_chat_show_details_v1';
    const THEME_STORAGE_KEY = 'scotland_properties_theme_v1';
    const PAGE_SIZE_STORAGE_KEY = 'scotland_properties_page_size_v1';
    const ALLOWED_PAGE_SIZES = [10, 20, 50, 100];
    const FILTERS_STORAGE_KEY = 'scotland_properties_filters_v1';
    const MODE_PROFILES_STORAGE_KEY = 'scotland_properties_mode_profiles_v1';
    const PANES_STORAGE_KEY = 'scotland_properties_panes_v2';

    const LEGACY_KEYS = {
        scotland_properties_chat_messages_v1: 'glasgow_property_chat_messages_v1',
        scotland_properties_chat_show_details_v1: 'glasgow_property_chat_show_details_v1',
        scotland_properties_theme_v1: 'glasgow_property_theme_v1',
        scotland_properties_page_size_v1: 'glasgow_property_page_size_v1',
        scotland_properties_filters_v1: 'glasgow_property_filters_v1',
        scotland_properties_mode_profiles_v1: 'glasgow_property_mode_profiles_v1',
        scotland_properties_panes_v2: 'glasgow_property_panes_v2'
    };

    function readStorageWithLegacy(newKey, isScoped) {
        if (!window.localStorage) return null;
        const resolvedNew = isScoped ? scopedStorageKey(newKey) : newKey;
        const val = window.localStorage.getItem(resolvedNew);
        if (val !== null) return val;
        const legacyBase = LEGACY_KEYS[newKey];
        if (!legacyBase) return null;
        const resolvedLegacy = isScoped ? scopedStorageKey(legacyBase) : legacyBase;
        const legacyVal = window.localStorage.getItem(resolvedLegacy);
        if (legacyVal !== null) {
            try { window.localStorage.setItem(resolvedNew, legacyVal); } catch (e) {}
            return legacyVal;
        }
        return null;
    }
    const RURAL_ONLY_PRESET_RULES = new Set([
        'substantial land or plenty of outdoor space (>= 0.5 acres / extensive grounds)',
        'secluded / quiet rural setting with countryside views',
        'gated entrance or private walled grounds',
        'gated entrance or electric private gates',
        'outbuildings, barn, stables or workshop',
        'wood-burning stove / log burner or aga'
    ]);
    const SHARED_RURAL_PRESET_RULES = new Set([
        'private driveway for 2+ cars',
        'dedicated home office / study'
    ]);
    const DEFAULT_PANE_STATE = {
        sidebarCollapsed: false,
        showCriteriaPane: false,
        showSuggestedChips: false,
        showScottishFinance: false,
        showTransitSection: true,
        showScrapeSection: false,
        compactCards: true
    };
    const MAX_PERSISTED_CHAT_MESSAGES = 20;

    function loadPersistedChatMessages() {
        try {
            const raw = readStorageWithLegacy(CHAT_MESSAGES_STORAGE_KEY, true);
            if (!raw) return [];
            const parsed = JSON.parse(raw);
            if (!Array.isArray(parsed)) return [];
            return parsed
                .filter(m => m && typeof m === 'object'
                    && (m.role === 'user' || m.role === 'assistant')
                    && typeof m.content === 'string')
                .slice(-MAX_PERSISTED_CHAT_MESSAGES)
                .map(m => ({
                    role: m.role,
                    content: m.content,
                    tools: Array.isArray(m.tools) ? m.tools : [],
                    actions: Array.isArray(m.actions) ? m.actions : [],
                    thinking: typeof m.thinking === 'string' ? m.thinking : '',
                    showDetails: null
                }));
        } catch (e) {
            return [];
        }
    }

    function savePersistedChatMessages(messages) {
        try {
            if (!window.localStorage) return;
            const trimmed = Array.isArray(messages)
                ? messages
                    .filter(m => m && typeof m === 'object'
                        && (m.role === 'user' || m.role === 'assistant')
                        && typeof m.content === 'string')
                    .slice(-MAX_PERSISTED_CHAT_MESSAGES)
                    .map(m => ({
                        role: m.role,
                        content: m.content,
                        tools: Array.isArray(m.tools) ? m.tools : [],
                        actions: Array.isArray(m.actions) ? m.actions : [],
                        thinking: typeof m.thinking === 'string' && m.thinking.length > 2000
                            ? (m.thinking.slice(0, 2000) + '…')
                            : (typeof m.thinking === 'string' ? m.thinking : '')
                    }))
                : [];
            window.localStorage.setItem(scopedStorageKey(CHAT_MESSAGES_STORAGE_KEY), JSON.stringify(trimmed));
        } catch (e) {}
    }

    function loadPersistedChatShowDetails() {
        try {
            return readStorageWithLegacy(CHAT_DETAILS_STORAGE_KEY, true) === 'true';
        } catch (e) {
            return false;
        }
    }

    function savePersistedChatShowDetails(val) {
        try {
            if (!window.localStorage) return;
            window.localStorage.setItem(scopedStorageKey(CHAT_DETAILS_STORAGE_KEY), val ? 'true' : 'false');
        } catch (e) {}
    }

    function loadPersistedTheme() {
        try {
            const saved = readStorageWithLegacy(THEME_STORAGE_KEY, false);
            if (saved === 'dark' || saved === 'light') {
                return saved;
            }
        } catch (e) {}
        try {
            if (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) {
                return 'dark';
            }
        } catch (e) {}
        return 'light';
    }

    function savePersistedTheme(theme) {
        try {
            if (!window.localStorage) return;
            if (theme === 'dark' || theme === 'light') {
                window.localStorage.setItem(THEME_STORAGE_KEY, theme);
            }
        } catch (e) {}
    }

    function loadPersistedPageSize() {
        try {
            const raw = readStorageWithLegacy(PAGE_SIZE_STORAGE_KEY, true);
            const parsed = parseInt(raw, 10);
            if (ALLOWED_PAGE_SIZES.includes(parsed)) {
                return parsed;
            }
        } catch (e) {}
        return 20;
    }

    function savePersistedPageSize(size) {
        try {
            if (!window.localStorage) return;
            const parsed = parseInt(size, 10);
            if (ALLOWED_PAGE_SIZES.includes(parsed)) {
                window.localStorage.setItem(scopedStorageKey(PAGE_SIZE_STORAGE_KEY), String(parsed));
            }
        } catch (e) {}
    }

    function loadPersistedPaneState() {
        const result = Object.assign({}, DEFAULT_PANE_STATE);
        try {
            const raw = readStorageWithLegacy(PANES_STORAGE_KEY, true);
            if (!raw) return result;
            const parsed = JSON.parse(raw);
            if (parsed && typeof parsed === 'object') {
                for (const key of Object.keys(DEFAULT_PANE_STATE)) {
                    if (typeof parsed[key] === 'boolean') {
                        result[key] = parsed[key];
                    }
                }
            }
        } catch (e) {}
        return result;
    }

    function savePersistedPaneState(panes) {
        try {
            if (!window.localStorage || !panes || typeof panes !== 'object') return;
            const sanitized = {};
            for (const key of Object.keys(DEFAULT_PANE_STATE)) {
                sanitized[key] = typeof panes[key] === 'boolean' ? panes[key] : DEFAULT_PANE_STATE[key];
            }
            window.localStorage.setItem(scopedStorageKey(PANES_STORAGE_KEY), JSON.stringify(sanitized));
        } catch (e) {}
    }

    function loadPersistedFilters() {
        const defaults = createInitialFilters();
        try {
            const raw = readStorageWithLegacy(FILTERS_STORAGE_KEY, true);
            if (!raw) return defaults;
            const parsed = JSON.parse(raw);
            if (!parsed || typeof parsed !== 'object') return defaults;
            const merged = Object.assign({}, defaults);
            const strKeys = ['portalProvider', 'centerLocation', 'secondCenterLocation', 'workflowFilter', 'searchMode'];
            for (const k of strKeys) {
                if (typeof parsed[k] === 'string') merged[k] = parsed[k];
            }
            if (!['COMMUTER', 'RURAL_QUIET'].includes(merged.searchMode)) {
                merged.searchMode = 'COMMUTER';
            }
            if (merged.searchMode === 'RURAL_QUIET' && isWholeScotlandText(merged.centerLocation)) {
                merged.centerLocation = '';
            }
            if (!['rightmove', 'onthemarket', 'all'].includes(merged.portalProvider)) {
                merged.portalProvider = defaults.portalProvider;
            }
            if (!['ALL', 'SHORTLISTED', 'HIDDEN'].includes(merged.workflowFilter)) {
                merged.workflowFilter = defaults.workflowFilter;
            }
            const numBounds = {
                radiusMiles: [0.5, 50],
                minServicesPerHour: [0, 60],
                maxPrice: [0, 10000000],
                minBedrooms: [0, 15],
                maxDoorToCentralCommuteMins: [5, 240],
                maxSecondCommuteMins: [5, 240],
                depositPct: [0, 100],
                maxUpfrontCashGbp: [0, 10000000],
                minPlotAcres: [0, 500]
            };
            for (const [k, [minV, maxV]] of Object.entries(numBounds)) {
                if (typeof parsed[k] === 'number' && Number.isFinite(parsed[k])) {
                    merged[k] = Math.min(maxV, Math.max(minV, parsed[k]));
                }
            }
            if (parsed.offersOverPremiumPct === null) {
                merged.offersOverPremiumPct = null;
            } else if (typeof parsed.offersOverPremiumPct === 'number' && Number.isFinite(parsed.offersOverPremiumPct)) {
                merged.offersOverPremiumPct = Math.min(50, Math.max(-20, parsed.offersOverPremiumPct));
            }
            const boolKeys = ['requireFreeStationParking', 'requireStepFreeCategoryA', 'firstTimeBuyer', 'additionalDwelling', 'requireSubstantialLand', 'requireGated'];
            for (const k of boolKeys) {
                if (typeof parsed[k] === 'boolean') merged[k] = parsed[k];
            }
            if (merged.additionalDwelling) merged.firstTimeBuyer = false;
            if (Array.isArray(parsed.propertyTypes)) {
                merged.propertyTypes = parsed.propertyTypes.filter(t => ALL_PROPERTY_TYPES.includes(t));
            }
            if (Array.isArray(parsed.transportModes)) {
                const validModes = ALL_TRANSPORT_MODES.map(m => m.id);
                merged.transportModes = parsed.transportModes.filter(m => validModes.includes(m));
            }
            if (Array.isArray(parsed.dynamicCriteria)) {
                merged.dynamicCriteria = parsed.dynamicCriteria
                    .filter(c => c && typeof c.rule === 'string' && c.rule.trim())
                    .map(c => ({
                        rule: c.rule.trim(),
                        priority: ['MUST_HAVE', 'HIGH', 'MEDIUM', 'NICE_TO_HAVE'].includes(c.priority) ? c.priority : 'HIGH'
                    }));
            }
            merged.bypassHardFilters = false;
            return merged;
        } catch (e) {
            return defaults;
        }
    }

    function savePersistedFilters(filters) {
        try {
            if (!window.localStorage || !filters || typeof filters !== 'object') return;
            const copy = Object.assign({}, filters, { bypassHardFilters: false });
            window.localStorage.setItem(scopedStorageKey(FILTERS_STORAGE_KEY), JSON.stringify(copy));
        } catch (e) {}
    }

    function clearPersistedFilters() {
        try {
            if (window.localStorage) {
                window.localStorage.removeItem(scopedStorageKey(FILTERS_STORAGE_KEY));
            }
        } catch (e) {}
    }

    function normalizeModeKey(mode) {
        return String(mode || '').trim().toUpperCase() === 'RURAL_QUIET' ? 'RURAL_QUIET' : 'COMMUTER';
    }

    function isWholeScotlandText(val) {
        const norm = String(val || '').trim().toLowerCase().replace(/\s+/g, ' ');
        return /^(whole scotland|all scotland|all of scotland|scotland|scotland-wide|scotland wide)$/.test(norm);
    }

    function sanitizeCriteriaArray(list) {
        if (!Array.isArray(list)) return [];
        return list
            .filter(c => c && typeof c.rule === 'string' && c.rule.trim())
            .map(c => ({
                rule: c.rule.trim(),
                priority: ['MUST_HAVE', 'HIGH', 'MEDIUM', 'NICE_TO_HAVE'].includes(c.priority) ? c.priority : 'HIGH'
            }));
    }

    function stripLeakedRuralPresetCriteria(criteria) {
        const list = sanitizeCriteriaArray(criteria);
        let removedAny = false;
        const cleaned = list.filter(c => {
            const lower = c.rule.toLowerCase();
            if (RURAL_ONLY_PRESET_RULES.has(lower)) {
                removedAny = true;
                return false;
            }
            return true;
        });
        const onlySharedLeft = cleaned.length > 0
            && cleaned.every(c => SHARED_RURAL_PRESET_RULES.has(c.rule.toLowerCase()));
        if (!removedAny && !onlySharedLeft) {
            return { criteria: list, changed: false };
        }
        if (onlySharedLeft || cleaned.length === 0) {
            return {
                criteria: createInitialCriteria(),
                changed: true
            };
        }
        return {
            criteria: cleaned,
            changed: true
        };
    }

    function loadAllModeProfiles() {
        try {
            const raw = readStorageWithLegacy(MODE_PROFILES_STORAGE_KEY, true);
            if (!raw) return {};
            const parsed = JSON.parse(raw);
            return (parsed && typeof parsed === 'object') ? parsed : {};
        } catch (e) {
            return {};
        }
    }

    function loadModeProfile(mode) {
        const key = normalizeModeKey(mode);
        const all = loadAllModeProfiles();
        const entry = all && all[key];
        if (!entry || typeof entry !== 'object') return null;
        const propertyTypes = Array.isArray(entry.propertyTypes)
            ? entry.propertyTypes.filter(t => ALL_PROPERTY_TYPES.includes(t))
            : null;
        const dynamicCriteria = Array.isArray(entry.dynamicCriteria)
            ? sanitizeCriteriaArray(entry.dynamicCriteria)
            : null;
        const centerLocation = (typeof entry.centerLocation === 'string' && entry.centerLocation.trim())
            ? entry.centerLocation.trim()
            : '';
        const radiusMiles = (typeof entry.radiusMiles === 'number' && Number.isFinite(entry.radiusMiles))
            ? Math.min(50, Math.max(0.5, entry.radiusMiles))
            : null;
        const minPlotAcres = (typeof entry.minPlotAcres === 'number' && Number.isFinite(entry.minPlotAcres))
            ? Math.min(500, Math.max(0, entry.minPlotAcres))
            : 0;
        const requireSubstantialLand = typeof entry.requireSubstantialLand === 'boolean' ? entry.requireSubstantialLand : false;
        const requireGated = typeof entry.requireGated === 'boolean' ? entry.requireGated : false;
        return {
            propertyTypes,
            dynamicCriteria,
            centerLocation,
            radiusMiles,
            minPlotAcres,
            requireSubstantialLand,
            requireGated
        };
    }

    function saveModeProfile(mode, profile) {
        try {
            if (!window.localStorage || !profile || typeof profile !== 'object') return;
            const key = normalizeModeKey(mode);
            const all = loadAllModeProfiles();
            const existing = (all && all[key] && typeof all[key] === 'object') ? all[key] : {};
            const saved = {
                propertyTypes: Array.isArray(profile.propertyTypes)
                    ? profile.propertyTypes.filter(t => ALL_PROPERTY_TYPES.includes(t))
                    : (Array.isArray(existing.propertyTypes)
                        ? existing.propertyTypes.filter(t => ALL_PROPERTY_TYPES.includes(t))
                        : (key === 'RURAL_QUIET' ? [...RURAL_DEFAULT_PROPERTY_TYPES] : [...COMMUTER_DEFAULT_PROPERTY_TYPES])),
                dynamicCriteria: Array.isArray(profile.dynamicCriteria)
                    ? sanitizeCriteriaArray(profile.dynamicCriteria)
                    : (Array.isArray(existing.dynamicCriteria) ? sanitizeCriteriaArray(existing.dynamicCriteria) : [])
            };
            const hasCenterProp = Object.prototype.hasOwnProperty.call(profile, 'centerLocation');
            if (hasCenterProp) {
                const rawCenter = typeof profile.centerLocation === 'string' ? profile.centerLocation.trim() : '';
                if (key === 'RURAL_QUIET' && (!rawCenter || isWholeScotlandText(rawCenter))) {
                    saved.centerLocation = 'Whole Scotland';
                } else if (rawCenter) {
                    saved.centerLocation = rawCenter;
                }
            } else if (typeof existing.centerLocation === 'string' && existing.centerLocation.trim()) {
                saved.centerLocation = existing.centerLocation.trim();
            }
            if (typeof profile.radiusMiles === 'number' && Number.isFinite(profile.radiusMiles)) {
                saved.radiusMiles = Math.min(50, Math.max(0.5, profile.radiusMiles));
            } else if (typeof existing.radiusMiles === 'number' && Number.isFinite(existing.radiusMiles)) {
                saved.radiusMiles = Math.min(50, Math.max(0.5, existing.radiusMiles));
            }
            if (key === 'RURAL_QUIET') {
                if (typeof profile.minPlotAcres === 'number' && Number.isFinite(profile.minPlotAcres)) {
                    saved.minPlotAcres = Math.min(500, Math.max(0, profile.minPlotAcres));
                } else if (typeof existing.minPlotAcres === 'number' && Number.isFinite(existing.minPlotAcres)) {
                    saved.minPlotAcres = Math.min(500, Math.max(0, existing.minPlotAcres));
                }
                saved.requireSubstantialLand = typeof profile.requireSubstantialLand === 'boolean'
                    ? profile.requireSubstantialLand
                    : Boolean(existing.requireSubstantialLand);
                saved.requireGated = typeof profile.requireGated === 'boolean'
                    ? profile.requireGated
                    : Boolean(existing.requireGated);
            }
            all[key] = saved;
            window.localStorage.setItem(scopedStorageKey(MODE_PROFILES_STORAGE_KEY), JSON.stringify(all));
        } catch (e) {}
    }

    function applyServerPreferencesToFilters(baseFilters, prefs) {
        const target = Object.assign({}, createInitialFilters(), baseFilters || {});
        if (!prefs || typeof prefs !== 'object') return target;
        if (typeof prefs.centerLocation === 'string' && prefs.centerLocation.trim()) {
            target.centerLocation = prefs.centerLocation.trim();
        }
        if (typeof prefs.radiusMiles === 'number' && Number.isFinite(prefs.radiusMiles)) {
            target.radiusMiles = Math.min(50, Math.max(0.5, prefs.radiusMiles));
        }
        if (Array.isArray(prefs.propertyTypes)) {
            target.propertyTypes = prefs.propertyTypes.filter(t => ALL_PROPERTY_TYPES.includes(t));
        }
        const validModes = ALL_TRANSPORT_MODES.map(m => m.id);
        if (Array.isArray(prefs.transportModes)) {
            target.transportModes = prefs.transportModes.filter(m => validModes.includes(m));
        }
        if (typeof prefs.minServicesPerHour === 'number' && Number.isFinite(prefs.minServicesPerHour)) {
            target.minServicesPerHour = Math.min(60, Math.max(0, prefs.minServicesPerHour));
        }
        if (typeof prefs.maxPrice === 'number' && Number.isFinite(prefs.maxPrice)) {
            target.maxPrice = Math.min(10000000, Math.max(0, prefs.maxPrice));
        }
        if (typeof prefs.minBedrooms === 'number' && Number.isFinite(prefs.minBedrooms)) {
            target.minBedrooms = Math.min(15, Math.max(0, prefs.minBedrooms));
        }
        if (typeof prefs.maxDoorToCentralCommuteMins === 'number' && Number.isFinite(prefs.maxDoorToCentralCommuteMins)) {
            target.maxDoorToCentralCommuteMins = Math.min(240, Math.max(5, prefs.maxDoorToCentralCommuteMins));
        }
        if (typeof prefs.portalProvider === 'string' && ['rightmove', 'onthemarket', 'all'].includes(prefs.portalProvider)) {
            target.portalProvider = prefs.portalProvider;
        }
        if (typeof prefs.requireFreeStationParking === 'boolean') {
            target.requireFreeStationParking = prefs.requireFreeStationParking;
        }
        if (typeof prefs.requireStepFreeCategoryA === 'boolean') {
            target.requireStepFreeCategoryA = prefs.requireStepFreeCategoryA;
        }
        if (typeof prefs.secondCenterLocation === 'string') {
            target.secondCenterLocation = prefs.secondCenterLocation;
        }
        if (typeof prefs.maxSecondCommuteMins === 'number' && Number.isFinite(prefs.maxSecondCommuteMins)) {
            target.maxSecondCommuteMins = Math.min(240, Math.max(5, prefs.maxSecondCommuteMins));
        }
        if (Array.isArray(prefs.secondTransportModes)) {
            target.secondTransportModes = prefs.secondTransportModes.filter(m => validModes.includes(m));
        }
        if (prefs.offersOverPremiumPct === null || typeof prefs.offersOverPremiumPct === 'number') {
            target.offersOverPremiumPct = prefs.offersOverPremiumPct;
        }
        if (typeof prefs.depositPct === 'number' && Number.isFinite(prefs.depositPct)) {
            target.depositPct = Math.min(100, Math.max(0, prefs.depositPct));
        }
        if (typeof prefs.firstTimeBuyer === 'boolean') {
            target.firstTimeBuyer = prefs.firstTimeBuyer;
        }
        if (typeof prefs.additionalDwelling === 'boolean') {
            target.additionalDwelling = prefs.additionalDwelling;
        }
        if (target.additionalDwelling) {
            target.firstTimeBuyer = false;
        }
        if (typeof prefs.maxUpfrontCashGbp === 'number' && Number.isFinite(prefs.maxUpfrontCashGbp)) {
            target.maxUpfrontCashGbp = Math.min(10000000, Math.max(0, prefs.maxUpfrontCashGbp));
        }
        if (typeof prefs.searchMode === 'string') {
            target.searchMode = prefs.searchMode.toUpperCase() === 'RURAL_QUIET' ? 'RURAL_QUIET' : 'COMMUTER';
        }
        if (typeof prefs.minPlotAcres === 'number' && Number.isFinite(prefs.minPlotAcres)) {
            target.minPlotAcres = Math.min(500, Math.max(0, prefs.minPlotAcres));
        }
        if (typeof prefs.requireSubstantialLand === 'boolean') {
            target.requireSubstantialLand = prefs.requireSubstantialLand;
        }
        if (typeof prefs.requireGated === 'boolean') {
            target.requireGated = prefs.requireGated;
        }
        if (Array.isArray(prefs.dynamicCriteria)) {
            target.dynamicCriteria = prefs.dynamicCriteria
                .filter(c => c && typeof c.rule === 'string' && c.rule.trim())
                .map(c => ({
                    rule: c.rule.trim(),
                    priority: ['MUST_HAVE', 'HIGH', 'MEDIUM', 'NICE_TO_HAVE'].includes(c.priority) ? c.priority : 'HIGH'
                }));
        }
        if (target.searchMode === 'RURAL_QUIET' && isWholeScotlandText(target.centerLocation)) {
            target.centerLocation = '';
        }
        target.bypassHardFilters = false;
        return target;
    }

    return {
        ALL_PROPERTY_TYPES: ALL_PROPERTY_TYPES,
        COMMUTER_DEFAULT_PROPERTY_TYPES: COMMUTER_DEFAULT_PROPERTY_TYPES,
        RURAL_DEFAULT_PROPERTY_TYPES: RURAL_DEFAULT_PROPERTY_TYPES,
        ALL_TRANSPORT_MODES: ALL_TRANSPORT_MODES,
        VIEWING_STATUS_OPTIONS: VIEWING_STATUS_OPTIONS,
        ALLOWED_PAGE_SIZES: ALLOWED_PAGE_SIZES,
        RURAL_ONLY_PRESET_RULES: RURAL_ONLY_PRESET_RULES,
        isWholeScotlandText: isWholeScotlandText,
        setActiveUserId: setActiveUserId,
        stripLeakedRuralPresetCriteria: stripLeakedRuralPresetCriteria,
        loadModeProfile: loadModeProfile,
        saveModeProfile: saveModeProfile,
        createInitialCriteria: createInitialCriteria,
        createResetCriteria: createResetCriteria,
        createRuralCriteria: createRuralCriteria,
        createDefaultScrapeJob: createDefaultScrapeJob,
        createDefaultQueueStats: createDefaultQueueStats,
        createDefaultCurrentUser: createDefaultCurrentUser,
        createDefaultScrapeJobsSnapshot: createDefaultScrapeJobsSnapshot,
        createDefaultCoverageStatus: createDefaultCoverageStatus,
        createInitialFilters: createInitialFilters,
        applyServerPreferencesToFilters: applyServerPreferencesToFilters,
        loadPersistedChatMessages: loadPersistedChatMessages,
        savePersistedChatMessages: savePersistedChatMessages,
        loadPersistedChatShowDetails: loadPersistedChatShowDetails,
        savePersistedChatShowDetails: savePersistedChatShowDetails,
        loadPersistedTheme: loadPersistedTheme,
        savePersistedTheme: savePersistedTheme,
        loadPersistedPageSize: loadPersistedPageSize,
        savePersistedPageSize: savePersistedPageSize,
        loadPersistedPaneState: loadPersistedPaneState,
        savePersistedPaneState: savePersistedPaneState,
        loadPersistedFilters: loadPersistedFilters,
        savePersistedFilters: savePersistedFilters,
        clearPersistedFilters: clearPersistedFilters
    };
})();
