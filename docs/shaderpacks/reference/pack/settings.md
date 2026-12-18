# Settings and presets

**Location**  The file named by `pack.options`.\
**Consumers**  The settings screen and scalar expressions. Shader code receives only the values you explicitly send.

The [First Light example](../../../../examples/shaderpacks/first-light/kavora/options.json) has one slider. The following fragment also illustrates a toggle, a discrete choice and a preset.

```json
{
  "options": [
    {
      "key": "mist",
      "min": 0,
      "max": 1,
      "step": 1,
      "unit": "TOGGLE",
      "initial": 1
    },
    {
      "key": "strength",
      "min": 0,
      "max": 100,
      "step": 5,
      "unit": "PCT",
      "initial": 65,
      "enabled": "mist"
    },
    {
      "key": "resolution",
      "choices": [
        256,
        512,
        1024
      ],
      "initial": 512,
      "unit": "PX",
      "deferred": true
    }
  ],
  "pages": {
    "root": {
      "columns": 2,
      "items": [
        {
          "option": "mist"
        },
        {
          "option": "strength"
        },
        {
          "option": "resolution"
        },
        {
          "presets": true
        }
      ]
    }
  },
  "presets": [
    {
      "name": "soft",
      "values": {
        "mist": 1,
        "strength": 35
      }
    }
  ]
}
```

`initial` is the stored integer value. Supply either a range with a positive step that divides the span, or an array of distinct integer choices. A range is a slider. Choices cycle, even for evenly spaced values. `TOGGLE` expects 0 and 1. `PCT` and `PX` set the display unit. `EV` stores tenths of a stop. Do your own conversion in the frame expression.

## Use the setting

```json
{
  "parameters": [
    "mist?strength/100:0",
    "resolution",
    "0",
    "0"
  ]
}
```

Import `pack.parameters` as `controls`. The first component is the normalized strength. Disabling the control in the UI doesn't change the stored strength, so the expression explicitly tests `mist`.

```glsl
layout(std140,binding=KV_BIND_CONTROLS) uniform Settings { vec4 choice; };
vec3 addMist(vec3 c, vec3 haze) { return mix(c, haze, choice.x); }
```

## Names and storage

In `kavora/lang/en_us.json` add a label and optionally a tooltip.

```json
{
  "kv.option.strength": "Mist density",
  "kv.option.strength.tip": "Higher values hide distant terrain."
}
```

A key is an expression identifier and must be unique. Avoid names already used by built-ins, query aliases or validity flags. `enabled` reads options. `capability` controls availability in the menu. Still use `requires` on a program that needs a device feature. Use `deferred` for expensive changes such as shadow image size.

A folder named `amber` stores choices beside it in `amber.kavora.json`. An archive `amber.zip` uses `amber.zip.kavora.json`. A `.kavora` archive uses `amber.kavora.settings.json`. Leave these per-user files out of distributed packs. See [the menu schema](../fields.md) for nested pages, labels and history behavior.
