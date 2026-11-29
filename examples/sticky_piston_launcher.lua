-- Main-hand sticky piston: left-click a block to carry it, right-click to fire.
-- The player needs the client mod for the right-click event.
assert(MC.Command and MC.Command.run, "方块发射器需要启用命令 API")

local TOOL = "minecraft:sticky_piston"
local MAX_HELD = 5
local DAMAGE = 5
local SPEED = 2.0 -- Blocks per tick at launch.
local FLIGHT_TICKS = 60
local SCALE = 0.65
local slots = {{0, 1.25}, {-1.15, 0.45}, {1.15, 0.45}, {-0.85, 1.45}, {0.85, 1.45}}
local held, shots = {}, {}

local function view(direction, player)
    local yaw = math.rad(player.yaw)
    local right = {x = -math.cos(yaw), y = 0, z = -math.sin(yaw)}
    local up = {
        x = -direction.y * right.z,
        y = right.z * direction.x - right.x * direction.z,
        z = right.x * direction.y
    }
    return right, up
end

local function slotPosition(player, direction, right, up, index)
    local side, height = slots[index][1], slots[index][2]
    return {
        x = player.x + direction.x * 3 + side * right.x + height * up.x,
        y = player.y + 1.54 + direction.y * 3 + height * up.y - SCALE / 2,
        z = player.z + direction.z * 3 + side * right.z + height * up.z
    }
end

local function remove(uuid)
    if MC.Entity.exists(uuid) then MC.Entity.remove(uuid) end
end

local function restore(block, fallback)
    local origin = block.origin
    if MC.Block.isAir(origin.x, origin.y, origin.z, origin.dimension) then
        if MC.Block.set(origin.x, origin.y, origin.z, block.state.Name, origin.dimension,
            {states = block.state.Properties}) then return true end
    end
    local drop = fallback or origin
    if MC.Item.exists(block.state.Name) then
        return MC.Entity.spawn("minecraft:item", drop.x + 0.5, drop.y + 0.5, drop.z + 0.5,
            drop.dimension, {item = {id = block.state.Name, count = 1}})
    end
    return false
end

local function releaseHeld(uuid, fallback)
    local blocks = held[uuid]
    if not blocks then return end
    for index = #blocks, 1, -1 do
        local block = blocks[index]
        if restore(block, fallback) then
            remove(block.display)
            table.remove(blocks, index)
        end
    end
    if #blocks == 0 then held[uuid] = nil end
end

MC.Event.onBlockAttacked(function(event)
    if event.hand ~= "main_hand" or event.itemId ~= TOOL then return end
    local uuid = event.playerUuid
    local blocks = held[uuid] or {}
    if #blocks >= MAX_HELD then
        MC.Chat.message(uuid, "最多可以悬浮 5 个方块")
        return
    end
    local block = MC.Block.get(event.x, event.y, event.z, event.dimension)
    if not block or block.air or block.id ~= event.blockId or block.hasBlockEntity then return end
    -- Multi-part blocks and technical blocks are unsuitable for single-block pickup.
    if not MC.Item.exists(block.id) or block.id == "minecraft:bedrock" or block.id == "minecraft:barrier"
        or block.states.half == "upper" or block.states.half == "lower" or block.states.extended == "true" then return end
    local player = MC.Player.position(uuid)
    local direction = MC.Player.lookDirection(uuid)
    if not player or not direction or player.dimension ~= event.dimension then return end
    local owner = MC.Entity.get(uuid)
    assert(owner and owner.hitbox, "请更新服务端 MC Lua IDE，脚本需要实体碰撞箱 hitbox")
    local right, up = view(direction, player)
    local position = slotPosition(player, direction, right, up, #blocks + 1)
    local state = {Name = block.id}
    if next(block.states) then state.Properties = block.states end
    local display = MC.Entity.spawn("minecraft:block_display", position.x, position.y, position.z, event.dimension, {
        block_state = state,
        teleport_duration = 2,
        transformation = {translation = {-SCALE / 2, 0, -SCALE / 2}, scale = {SCALE, SCALE, SCALE}},
        invulnerable = true
    })
    if not display then return end
    local removed = MC.Block.set(event.x, event.y, event.z, "minecraft:air", event.dimension)
    if not removed then remove(display) return end
    blocks[#blocks + 1] = {display = display, state = state, origin = block, position = position}
    held[uuid] = blocks
end)

MC.Event.onPlayerRightClick(function(event)
    if not event.pressed or event.itemId ~= TOOL then return end
    local uuid = event.playerUuid
    local blocks = held[uuid]
    if not blocks then return end
    local player = MC.Player.position(uuid)
    local direction = MC.Player.lookDirection(uuid)
    if not player or not direction or player.dimension ~= event.dimension then return end
    local right, up = view(direction, player)
    for index = #blocks, 1, -1 do
        local block = blocks[index]
        if block.origin.dimension == player.dimension then
            local p = slotPosition(player, direction, right, up, index)
            local projectile = MC.Entity.spawn("minecraft:falling_block", p.x, p.y, p.z, player.dimension, {
                BlockState = block.state, Time = 1, DropItem = true, HurtEntities = false,
                Motion = {direction.x * SPEED, direction.y * SPEED, direction.z * SPEED}
            })
            if projectile then
                local snapshot = MC.Entity.get(projectile)
                if snapshot then
                    shots[projectile] = {owner = uuid, dimension = player.dimension, previous = snapshot, age = 0}
                end
                remove(block.display)
                table.remove(blocks, index)
            end
        end
    end
    if #blocks == 0 then held[uuid] = nil end
end)

-- Sweep the falling block's hitbox along its actual movement since the last tick.
local axes = {{"x", "minX", "maxX"}, {"y", "minY", "maxY"}, {"z", "minZ", "maxZ"}}
local function hitTime(previous, current, target)
    local first, last = 0, 1
    for _, axis in ipairs(axes) do
        local key, low, high = axis[1], axis[2], axis[3]
        local minimum = target[low] - (current.hitbox[high] - current[key])
        local maximum = target[high] - (current.hitbox[low] - current[key])
        local start = previous[key]
        local delta = current[key] - start
        if math.abs(delta) < 0.000001 then
            if start < minimum or start > maximum then return nil end
        else
            local a, b = (minimum - start) / delta, (maximum - start) / delta
            first = math.max(first, math.min(a, b))
            last = math.min(last, math.max(a, b))
            if first > last then return nil end
        end
    end
    return first
end

local function damageFirstHit(shot, current)
    local previous = shot.previous
    local dx, dy, dz = current.x - previous.x, current.y - previous.y, current.z - previous.z
    local radius = math.sqrt(dx * dx + dy * dy + dz * dz) / 2 + 12
    local target, first = nil, math.huge
    for _, entity in ipairs(MC.Entity.nearby((current.x + previous.x) / 2,
        (current.y + previous.y) / 2, (current.z + previous.z) / 2, radius, shot.dimension)) do
        if entity.living and entity.health > 0 and not entity.invulnerable and entity.uuid ~= shot.owner then
            local hit = hitTime(previous, current, entity.hitbox)
            if hit and hit < first then
                target, first = entity, hit
            end
        end
    end
    if target then
        MC.Command.run("execute in " .. shot.dimension .. " run damage " .. target.uuid .. " " .. DAMAGE .. " minecraft:falling_block")
        return true
    end
end

MC.Event.onServerTick(function()
    for uuid, blocks in pairs(held) do
        local player = MC.Player.online(uuid) and MC.Player.position(uuid)
        local item = player and MC.Item.held(uuid)
        if not item or item.id ~= TOOL or player.dimension ~= blocks[1].origin.dimension then
            releaseHeld(uuid, player)
        else
            local direction = MC.Player.lookDirection(uuid)
            if direction then
                local right, up = view(direction, player)
                for index, block in ipairs(blocks) do
                    local p = slotPosition(player, direction, right, up, index)
                    local last = block.position
                    if p.x ~= last.x or p.y ~= last.y or p.z ~= last.z then
                        if MC.Entity.teleport(block.display, p.x, p.y, p.z, player.dimension) then block.position = p end
                    end
                end
            end
        end
    end
    for uuid, shot in pairs(shots) do
        shot.age = shot.age + 1
        local current = MC.Entity.get(uuid)
        if shot.age > FLIGHT_TICKS or (current and current.dimension ~= shot.dimension) then
            shots[uuid] = nil
        elseif current then
            if damageFirstHit(shot, current) then
                shots[uuid] = nil
                remove(uuid)
            else
                shot.previous = current
            end
        end
    end
end)

-- A falling block can land and disappear during the same tick it hits a target.
MC.Event.onEntityUnloaded(function(event)
    local shot = shots[event.entityUuid]
    if not shot then return end
    shots[event.entityUuid] = nil
    if event.dimension ~= shot.dimension then return end
    local previous = shot.previous
    local current = {x = event.entityX, y = event.entityY, z = event.entityZ, hitbox = {}}
    for _, axis in ipairs(axes) do
        local key, low, high = axis[1], axis[2], axis[3]
        local delta = current[key] - previous[key]
        current.hitbox[low] = previous.hitbox[low] + delta
        current.hitbox[high] = previous.hitbox[high] + delta
    end
    damageFirstHit(shot, current)
end)

MC.Event.onScriptStopped(function()
    for uuid in pairs(held) do
        local player = MC.Player.online(uuid) and MC.Player.position(uuid)
        releaseHeld(uuid, player)
    end
end)
