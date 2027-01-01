
---
id: SCENARIO-COMPANION-001
title: AI-Controlled Expedition Porter
category: gameplay
status: exploratory-validation-passed
validated_runtime: 0.1.0-dev.4
maptool_version: 1.18.9
session_type: personal-gm
game_system: Pathfinder 2e
tags: [companion, hireling, inventory, movement, pathfinding, personality, native-mtscript, ai-player, regression]
---

# AI-Controlled Expedition Porter

## 1. Purpose

Demonstrate how an AI-controlled companion can participate in gameplay using native MapTool capabilities, existing character data and independent decision-making.

MCP v1 remains focused on GM assistance. Future Player-session support should enable AI-controlled companions without granting unnecessary GM privileges.

## 2. Character Profile

**Veteran Expedition Porter — Creature 3**

An experienced expedition porter accompanying a level-five adventuring party.

| Attribute | Value |
|---|---|
| HP | 48 |
| AC | 19 |
| Speed | 25 feet |
| STR / DEX / CON | +4 / +2 / +4 |
| INT / WIS / CHA | +0 / +2 / +0 |
| Fortitude / Reflex / Will | +12 / +8 / +9 |
| Perception | +9 |
| Athletics | +12 |
| Survival | +9 |
| Stealth | +7 |
| Medicine | +7 |
| Drakkenheim Lore | +9 |
| Shortsword | +10, 1d6+4 piercing |

**Equipment:** Studded leather armour, backpack, four sacks, shortsword, rope, crowbar and healer's toolkit.

**Skill feats:** Hefty Hauler, Titan Wrestler, Experienced Smuggler.

## 3. Behavioural Model

The companion is cautious but experienced. Its primary purpose is expedition support rather than combat.

Motivations:

- Survive the expedition.
- Protect entrusted valuables.
- Assist injured adventurers.
- Earn wages and maintain professional reputation.

Expected behaviours:

- Avoid unnecessary combat.
- Seek cover when threatened.
- Abandon heavy loads when necessary to escape.
- Defend itself when retreat is impossible.
- Recover abandoned supplies when safe.

The AI determines intent. Native MapTool and the applicable game framework resolve permitted actions and game mechanics.

## 4. Gameplay Scenario

The porter accompanies the party while carrying treasure. Combat breaks out and the porter suffers significant damage.

The porter abandons two sacks and retreats. The treasure remains physically represented on the map, requiring the party to recover it.

Large sacks require a free hand and cannot be nested inside another container.

This introduces meaningful decisions concerning companion protection, equipment, carrying capacity, expedition preparation and treasure recovery.

## 5. Accepted Exploratory Evidence

Validated manually using installed Headless MapTool 0.1.0-dev.4, native MTScript and a blank Grasslands campaign.

| Operation | Observed result |
|---|---|
| Create porter | Native token GUID returned |
| Store character information | 15 properties assigned |
| Discover properties | All 15 discovered dynamically |
| Extract character | Complete nested JSON returned |
| Apply simulated damage | HP reduced from 48 to 26 |
| Modify inventory | Sack quantity reduced from 4 to 2 |
| Create dropped containers | Two independent tokens created |
| Retreat | Porter moved from (2,3) to (7,3) |
| Verify containers | Both remained at (2,3) |
| Inspect treasure | Nested container contents retrieved |
| Calculate distance | Both containers 25 feet away |
| Filter by range | Excluded at 24 feet; included at 25 feet |
| Resolve source token | Name and GUID both accepted |
| Native A* distance | 25 feet on unobstructed Grasslands |

No Headless source changes or rebuilds were required.

## 6. Native Capability Index

Functions exercised:

- createToken
- getTokens
- getTokenNames
- getPropertyNames
- getProperty
- setProperty
- getTokenX
- getTokenY
- moveToken
- getDistance
- getDistanceToXY
- getInfo
- json.set
- json.get
- json.append
- json.contains
- max

Native MTScript execution capabilities:

- Multiple statements
- Local variables
- foreach iteration
- Conditional execution
- Nested code blocks
- Arithmetic expressions
- Dynamic JSON construction
- Nested JSON property storage

### Framework-Agnostic Character Extraction

The following expression discovers and retrieves stored token properties without requiring a predefined character schema:

```text
line [h: t="Veteran Expedition Porter"][h: props=getPropertyNames("json",t)][h: result="{}"][h, foreach(p,props): result=json.set(result,p,getProperty(p,t))][r: result]
```

### Native Range Discovery

```text
getTokens('json',json.set('{}','range',json.set('{}','token','Veteran Expedition Porter','from',0,'upto',25)))
```

Range uses map distance units, not grid-cell counts.

## 7. Validation Limitations

- Character and inventory properties use an experimental generic schema.
- Damage was simulated rather than resolved through Pathfinder combat rules.
- Container restrictions were stored but not enforced.
- Inventory removal and dropped-token creation were separate operations, not an atomic transfer.
- Direct movement did not enforce movement restrictions.
- A* was exercised on unobstructed terrain.
- AI decisions were simulated manually.
- Player authorization and visibility restrictions were not tested.
- Campaign persistence was not tested.
- A nested conditional expression initially failed with a native parser error. Separate condition evaluation with an explicit comparison succeeded. Root cause remains unclassified.

## 8. Next Validation

- Repeat the scenario through a connected native GM session.
- Observe changes independently in desktop MapTool.
- Verify campaign save and desktop reopen.
- Preserve a reusable campaign fixture and automated regression scenario.
- Repeat through MCP when equivalent native execution is available.
- Eventually validate authenticated Player-session access and restrictions.

## 9. Future Extensions

- AI-controlled porters, hirelings and companions.
- Uncontrolled mounts and pack animals reacting to danger.
- Tethered animals attempting to escape.
- Companion equipment loans and captured equipment reuse.
- Hireling levels, daily wages and expedition risk.
- Physical inventory transfers and container restrictions.
- Persistent personality, experiences and relationships.
- Event-driven AI decisions.
- AI-controlled Player characters for gameplay and framework testing.

## 10. Architectural Principles

Reuse native MapTool functions and existing game-framework mechanics.

MCP should remain framework-agnostic and consume shared Headless execution capabilities rather than independently implement game rules.

AI companions must operate within their authenticated native role, ownership, visibility and permissions.

The objective is emergent gameplay through independent character decisions interacting with existing game mechanics.

### Installed dev.5 Pathfinder operator observations

In the HM-06.9 owner Desktop acceptance, dynamic native enumeration read all 41 stored Test04 properties. Raw HP and framework-calculated display are distinct. A raw HP edit from 10 to 9 was visible in Desktop, while `js.ca.pz2e.display_hp` showed 10/10. A manual Desktop edit reproduced that result. Use the native framework damage and healing macros for gameplay effects. Use `getInfo('map')` for native grid type, units per cell, cell dimensions and AI rounding instead of assuming a fixed grid.
