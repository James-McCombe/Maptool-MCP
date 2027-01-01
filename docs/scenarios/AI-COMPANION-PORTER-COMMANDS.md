
---
id: SCENARIO-COMPANION-001-COMMANDS
scenario: SCENARIO-COMPANION-001
title: Expedition Porter Native MTScript Validation
status: manually-validated
validation_date: 2027-01-01
headless_version: 0.1.0-dev.4
maptool_version: 1.18.9
session_type: personal-gm
startup_scenario: blank-campaign
map: Grasslands
tags: [mtscript, native-functions, examples, regression, json, inventory, distance, range, pathfinding]
---

# Expedition Porter — Native MTScript Command Reference

## 1. Environment

PowerShell:

```powershell
$version = 'F:\Headless-Runtimes\headless\0.1.0-dev.4'
py -3 "$version\start-uat.py" --scenario blank-campaign --java-home $env:JAVA_HOME
```

Wait for `ApplicationReady (Java)`.

Validation session ID:

`e8f91339b05849229d838e9410e8f709`

## 2. Create Character

```text
createToken(json.set('{}','name','Veteran Expedition Porter','tokenImage',json.get(getInfo('map'),'background paint'),'x',2,'y',3))
```

```text
getTokenNames('json')
```

Expected: one token named Veteran Expedition Porter.

Token image uses an existing map asset as a placeholder.

## 3. Core Statistics

```text
line [h: t="Veteran Expedition Porter"][h: setProperty("Level",3,t)][h: setProperty("HP",48,t)][h: setProperty("MaxHP",48,t)][h: setProperty("AC",19,t)][h: setProperty("Speed",25,t)][r: "Core statistics assigned"]
```

Verification:

```text
expr json.set('{}','Level',getProperty('Level','Veteran Expedition Porter'),'HP',getProperty('HP','Veteran Expedition Porter'),'MaxHP',getProperty('MaxHP','Veteran Expedition Porter'),'AC',getProperty('AC','Veteran Expedition Porter'),'Speed',getProperty('Speed','Veteran Expedition Porter'))
```

Expected:

```json
{"Level":3,"HP":48,"MaxHP":48,"AC":19,"Speed":25}
```

## 4. Abilities, Saves and Skills

```text
setProperty('Abilities',json.set('{}','STR',4,'DEX',2,'CON',4,'INT',0,'WIS',2,'CHA',0),'Veteran Expedition Porter')
```

```text
setProperty('Saves',json.set('{}','Fortitude',12,'Reflex',8,'Will',9),'Veteran Expedition Porter')
```

```text
setProperty('Skills',json.set('{}','Athletics',12,'Survival',9,'Stealth',7,'Medicine',7,'Drakkenheim Lore',9,'Perception',9),'Veteran Expedition Porter')
```

Verification:

```text
expr json.set('{}','Abilities',getProperty('Abilities','Veteran Expedition Porter'),'Saves',getProperty('Saves','Veteran Expedition Porter'),'Skills',getProperty('Skills','Veteran Expedition Porter'))
```

Observed: nested JSON objects and numeric values preserved.

## 5. Equipment and Skill Feats

```text
setProperty('Equipment',json.append('[]',json.set('{}','Name','Studded Leather Armor','Quantity',1,'Equipped',1),json.set('{}','Name','Backpack','Quantity',1,'Equipped',1),json.set('{}','Name','Sack','Quantity',4,'Equipped',0),json.set('{}','Name','Shortsword','Quantity',1,'Equipped',0),json.set('{}','Name','Rope','Quantity',1,'Equipped',0),json.set('{}','Name','Crowbar','Quantity',1,'Equipped',0),json.set('{}','Name','Healer Toolkit','Quantity',1,'Equipped',0)),'Veteran Expedition Porter')
```

```text
setProperty('SkillFeats',json.append('[]','Hefty Hauler','Titan Wrestler','Experienced Smuggler'),'Veteran Expedition Porter')
```

Verification:

```text
expr json.set('{}','Equipment',getProperty('Equipment','Veteran Expedition Porter'),'SkillFeats',getProperty('SkillFeats','Veteran Expedition Porter'))
```

Observed: arrays of objects and strings preserved.

## 6. Combat Profile and Creature Identity

```text
setProperty('Attacks',json.append('[]',json.set('{}','Name','Shortsword','Type','Melee','AttackBonus',10,'Damage','1d6+4','DamageType','Piercing')),'Veteran Expedition Porter')
```

```text
line [h: t="Veteran Expedition Porter"][h: setProperty("Size","Medium",t)][h: setProperty("Traits",json.append("[]","Human","Humanoid"),t)][h: setProperty("ExpeditionTraining","Experienced in navigating ruined buildings, securing recovered valuables, avoiding contaminated materials and extracting injured adventurers.",t)][r: "Creature characteristics assigned"]
```

## 7. Personality and Behaviour

```text
setProperty('Personality',json.set('{}','Temperament','Cautious but experienced','Occupation','Expedition Porter','CombatRole','Noncombatant','Motivations',json.append('[]','Survive the expedition','Protect entrusted valuables','Assist injured adventurers','Earn wages and maintain reputation'),'Behaviour',json.append('[]','Avoid direct combat','Seek cover when threatened','Abandon heavy loads when necessary to escape','Defend yourself when retreat is impossible','Recover abandoned supplies when safe')),'Veteran Expedition Porter')
```

Verification:

```text
expr json.set('{}','Attacks',getProperty('Attacks','Veteran Expedition Porter'),'Size',getProperty('Size','Veteran Expedition Porter'),'Traits',getProperty('Traits','Veteran Expedition Porter'),'ExpeditionTraining',getProperty('ExpeditionTraining','Veteran Expedition Porter'),'Personality',getProperty('Personality','Veteran Expedition Porter'))
```

## 8. Dynamic Property Discovery

```text
getPropertyNames('json','Veteran Expedition Porter')
```

Observed:

```json
["abilities","ac","attacks","equipment","expeditiontraining","hp","level","maxhp","personality","saves","size","skillfeats","skills","speed","traits"]
```

All 15 assigned properties were discovered.

Property names were returned in lowercase despite mixed-case assignment.

## 9. Framework-Agnostic Character Extraction

```text
line [h: t="Veteran Expedition Porter"][h: props=getPropertyNames("json",t)][h: result="{}"][h, foreach(p,props): result=json.set(result,p,getProperty(p,t))][r: result]
```

Observed: all 15 properties retrieved dynamically, preserving numeric values, strings, arrays and nested objects.

No predefined character schema was required.

## 10. Simulate Damage

```text
line [h: t="Veteran Expedition Porter"][h: previousHP=getProperty("HP",t)][h: damage=22][h: remainingHP=max(0,previousHP-damage)][h: setProperty("HP",remainingHP,t)][r: json.set("{}","PreviousHP",previousHP,"Damage",damage,"RemainingHP",getProperty("HP",t),"MaxHP",getProperty("MaxHP",t))]
```

Observed:

```json
{"PreviousHP":48,"Damage":22,"RemainingHP":26,"MaxHP":48}
```

This represents already-resolved damage, not Pathfinder combat resolution.

## 11. Remove Two Sacks from Inventory

```text
line [h: t="Veteran Expedition Porter"][h: equipment=getProperty("Equipment",t)][h: updated="[]"][h, foreach(item,equipment), code: {[h, if(json.get(item,"Name")=="Sack"): item=json.set(item,"Quantity",json.get(item,"Quantity")-2)][h: updated=json.append(updated,item)]}][h: setProperty("Equipment",updated,t)][r: getProperty("Equipment",t)]
```

Observed: sack quantity decreased from four to two. All other equipment remained unchanged.

Execute this mutation only once per fresh scenario.

## 12. Create Dropped Containers

```text
line [h: t="Veteran Expedition Porter"][h: x=getTokenX(0,t)][h: y=getTokenY(0,t)][h: image=json.get(getInfo("map"),"background paint")][h: sack1=createToken(json.set("{}","name","Dropped Sack 1","tokenImage",image,"x",x,"y",y))][h: sack2=createToken(json.set("{}","name","Dropped Sack 2","tokenImage",image,"x",x,"y",y))][r: json.append("[]",sack1,sack2)]
```

Verification:

```text
getTokenNames('json')
```

Observed:

```json
["Veteran Expedition Porter","Dropped Sack 1","Dropped Sack 2"]
```

Each container received an independent token GUID.

## 13. Extract Token Positions

```text
line [h: result="{}"][h, foreach(t,getTokenNames("json")): result=json.set(result,t,json.set("{}","X",getTokenX(0,t),"Y",getTokenY(0,t)))][r: result]
```

Observed before retreat:

```json
{"Veteran Expedition Porter":{"X":2,"Y":3},"Dropped Sack 1":{"X":2,"Y":3},"Dropped Sack 2":{"X":2,"Y":3}}
```

## 14. Retreat Five Grid Cells

```text
line [h: t="Veteran Expedition Porter"][h: x=getTokenX(0,t)][h: y=getTokenY(0,t)][h: moveToken(x+5,y,0,t)][r: json.set("{}","X",getTokenX(0,t),"Y",getTokenY(0,t))]
```

Observed:

```json
{"X":7,"Y":3}
```

Repeat the position extraction command from section 13.

Observed after retreat:

```json
{"Veteran Expedition Porter":{"X":7,"Y":3},"Dropped Sack 1":{"X":2,"Y":3},"Dropped Sack 2":{"X":2,"Y":3}}
```

Direct movement affected only the intended token.

## 15. Assign Container Contents

```text
setProperty('Container',json.set('{}','Type','Large Sack','HandsRequired',1,'CanBeNested',0,'Contents',json.append('[]',json.set('{}','Name','Gold Pieces','Quantity',350),json.set('{}','Name','Silver Goblet','Quantity',3))),'Dropped Sack 1')
```

```text
setProperty('Container',json.set('{}','Type','Large Sack','HandsRequired',1,'CanBeNested',0,'Contents',json.append('[]',json.set('{}','Name','Silver Pieces','Quantity',800),json.set('{}','Name','Bronze Statuette','Quantity',2))),'Dropped Sack 2')
```

Container restrictions are descriptive properties, not enforced mechanics.

## 16. Discover Containers by Property

```text
json.contains(getPropertyNames('json','Dropped Sack 1'),'container')
```

Observed: `1`.

```text
line [h: result="{}"][h, foreach(t,getTokenNames("json")), code: {[h: hasContainer=json.contains(getPropertyNames("json",t),"container")][h, if(hasContainer==1): result=json.set(result,t,json.set("{}","X",getTokenX(0,t),"Y",getTokenY(0,t),"Container",getProperty("Container",t)))]}][r: result]
```

Observed: both dropped containers returned with coordinates and complete contents. The porter was excluded.

## 17. Geometric Distance

```text
getDistance('Dropped Sack 1',1,'Veteran Expedition Porter')
```

Observed: `25`.

Dynamic distance extraction:

```text
line [h: result="{}"][h, foreach(t,getTokenNames("json")), code: {[h: hasContainer=json.contains(getPropertyNames("json",t),"container")][h, if(hasContainer==1): result=json.set(result,t,getDistance(t,1,"Veteran Expedition Porter"))]}][r: result]
```

Observed:

```json
{"Dropped Sack 1":25,"Dropped Sack 2":25}
```

## 18. Native Range Filtering

Use the actual source token name or its GUID.

```text
getTokens('json',json.set('{}','range',json.set('{}','token','Veteran Expedition Porter','from',0,'upto',25)))
```

Observed: both dropped sack GUIDs returned.

Boundary tests:

```text
getTokens('json',json.set('{}','range',json.set('{}','token','Veteran Expedition Porter','from',0,'upto',24)))
```

Expected: `[]`.

```text
getTokens('json',json.set('{}','range',json.set('{}','token','Veteran Expedition Porter','from',0,'upto',5)))
```

Observed: `[]`.

```text
getTokens('json',json.set('{}','range',json.set('{}','token','Veteran Expedition Porter','from',0,'upto',100)))
```

Expected: both dropped sack GUIDs.

The original session independently verified the 24-, 25-, 5- and 100-unit boundaries using the source GUID, and the 25-unit boundary using the source name.

## 19. Native A* Pathfinding Distance

```text
getDistanceToXY(2,3,1,'Veteran Expedition Porter')
```

Observed: `25`.

The unobstructed native pathfinding distance matched the geometric distance.

## 20. AI Function Semantics Index

### Coordinate and Distance Units

| Function | Validated units or behaviour |
|---|---|
| createToken with x/y | Grid coordinates in this scenario |
| getTokenX(0, token) | Grid coordinate |
| getTokenY(0, token) | Grid coordinate |
| moveToken(x,y,0,token) | Grid coordinates |
| getDistance(token,1,source) | Map distance units |
| getDistanceToXY(x,y,1,source) | Map distance units returned for tested grid destination |
| getTokens range.from | Map distance units |
| getTokens range.upto | Map distance units, inclusive upper boundary in this scenario |

Grasslands uses five feet per grid cell.

Verified relationship:

- Start position: (2,3)
- Destination: (7,3)
- Grid displacement: 5 cells
- Geometric distance: 25 feet
- Native pathfinding distance: 25 feet
- Range required to discover containers: 25 feet

**AI usage rule:** Do not confuse grid coordinates, pixel coordinates and map distance units.

Range and distance results in this scenario are feet because the map uses feet. Other map configurations may use different distance units.

Pixel-coordinate modes were not tested in this scenario.

### Token Identification

- Token names accepted for the tested property, coordinate, movement and distance operations.
- Token names and GUIDs both accepted as the source of range filtering.
- getTokens returns token GUIDs.
- getTokenNames returns token names.
- Range filtering excluded the source token in the tested scenario.

### Property and JSON Behaviour

- Assigned property names were returned in lowercase.
- Numeric values remained numeric.
- JSON objects remained nested objects.
- JSON arrays remained arrays.
- Dynamic property extraction required no predefined schema.
- Native foreach supported JSON array iteration.
- Native conditional code blocks supported selective inventory modification.

## 21. Diagnostic Observations

### Range Units — Resolved

Initial range queries using upper limits of 5 and 6 returned empty arrays.

The cause was an incorrect assumption that range was measured in grid cells.

Subsequent tests established that the tested range uses map distance units.

Classification: usage misunderstanding, not a confirmed Headless defect.

### Native Conditional Expression — Unclassified

Original failing command:

```text
line [h: result="{}"][h, foreach(t,getTokenNames("json")), code: {[h, if(json.contains(getPropertyNames("json",t),"container")): result=json.set(result,t,json.set("{}","X",getTokenX(0,t),"Y",getTokenY(0,t),"Container",getProperty("Container",t)))]}][r: result]
```

Native error:

```text
Roll option "if": bad option parameters 1.
```

Successful alternative:

```text
[h: hasContainer=json.contains(getPropertyNames("json",t),"container")]
[h, if(hasContainer==1): ...]
```

The separate assignment and explicit comparison resolved the observed failure. Which change was necessary has not been isolated.

Classification: native syntax or compatibility observation; no confirmed Headless defect.

Native error propagation and subsequent execution recovery were demonstrated.

## 22. Final Expected State

| Token | Position | State |
|---|---|---|
| Veteran Expedition Porter | (7,3) | 26/48 HP, two sacks remaining |
| Dropped Sack 1 | (2,3) | 350 gp, three silver goblets |
| Dropped Sack 2 | (2,3) | 800 sp, two bronze statuettes |

Both containers are 25 feet from the porter.

## 23. Validation Status

Passed:

- Native character creation.
- Dynamic property discovery and extraction.
- Structured JSON storage.
- Arithmetic and state mutation.
- Conditional inventory modification.
- Independent container creation.
- Relative token movement.
- Property-based discovery.
- Geometric distance.
- Native range boundary filtering.
- Unobstructed native A* pathfinding.

Pending:

- Connected GM session.
- Independent desktop observer validation.
- Campaign save and reopen.
- Authenticated Player permissions and visibility.
- MCP execution of equivalent operations.
- Automated regression conversion.
- Actual Pathfinder inventory and combat enforcement.

## 24. Reproduction Notes

Run the mutation commands sequentially in a fresh disposable campaign.

Do not repeatedly execute damage, inventory removal, relative movement or token creation commands against an already modified scenario.

Token GUIDs are generated dynamically and must not be hardcoded into reusable tests.

This document records manually observed native behaviour. It does not establish complete qualification of every function overload or replace the canonical native function index.

No Headless application source changes or rebuilds were required during this validation.
