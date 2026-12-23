# Items a client mod places as another block

Networks that build custom blocks often give players an item of one block and answer the placement with another block. A
client shows the item's own block until that answer arrives. A network's own client mod can hide the flash by placing the
final block at once. CultAC predicts what an unmodified client does, so it takes such a client to hold the item's own block, and
flags what the player then does with the other one, such as breaking it at once and digging on behind it.

`client-placed-blocks` in `config.yml` tells CultAC about these items. The bundled file does not have the key, and without it
nothing changes. `/cult reload` applies a change to the placements after it.

```yaml
client-placed-blocks:
  - item: minecraft:bedrock
    components:
      minecraft:custom_data:
        PublicBukkitValues:
          "mynetwork:id": "my_block"
    placed-as: minecraft:moss_block
```

- `item`: the item's id.
- `components`: values the item must hold, by data component, as the server sends them. An item may hold more than the listed
  ones. A list must match whole. Without `components` every item of that id matches.
- `placed-as`: the block the mod places, as commands write it, such as `minecraft:oak_log[axis=x]`. Properties you leave out keep the block's defaults.

An entry CultAC can't read, or with an unknown key or an empty value, is left out, with a warning in the console. The first matching entry counts.

## What it allows

From the placement until the client has applied the server's answer to it, the placed block may be either one. The client may:

- break the listed block at once and go on through its place, when the held item breaks that block at once;
- finish breaking it, in the time that block takes.

Once the client has applied the answer, this ends. A dig on the listed block that began before the answer, and that nothing has shown
to be complete yet, then counts only if the server answered with the listed block. Where the server kept the item's own block, a
client of the mod that goes on through the cell is flagged. A break that was already shown before the answer stays, like every break
CultAC predicts, until the server answers that dig.

If players can break the item's own block, a dig that began before the answer keeps the listed block's breaking time after it. List
such an item only when that is acceptable; for a block nobody can break, like bedrock, it makes no difference.

Everything else is judged by the item's own block, and players without the mod are judged as before. List an item only when both
blocks have the same collision shape and its own block is no easier to break than the listed one, as with bedrock placed as
moss; any other pair still raises false flags. List only blocks the server really answers with: until its answer arrives,
a player can treat the block as the listed one.
