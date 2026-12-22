package com.glassplayer.tv.hub.voice

internal data class FranchiseCueRule(
    val cues: List<String>,
    val titleSubstrings: List<String>
)

internal val FRANCHISE_SCENE_CUES = listOf(
    // Harry Potter
    FranchiseCueRule(
        cues = listOf("cup", "triwizard", "graveyard", "cedric", "goblet", "maze", "yule ball", "barty crouch", "moody"),
        titleSubstrings = listOf("goblet of fire")
    ),
    FranchiseCueRule(
        cues = listOf("chamber", "basilisk", "tom riddle", "fawkes", "aragog", "parseltongue", "flying car"),
        titleSubstrings = listOf("chamber of secrets")
    ),
    FranchiseCueRule(
        cues = listOf("azkaban", "dementor", "sirius", "buckbeak", "time turner", "lupin", "werewolf", "expecto patronum", "marauder", "knight bus"),
        titleSubstrings = listOf("prisoner of azkaban")
    ),
    FranchiseCueRule(
        cues = listOf("stone", "sorcerer", "philosopher", "fluffy", "mirror of erised", "sorting hat", "diagon alley", "chess", "platform 9"),
        titleSubstrings = listOf("sorcerer s stone", "philosopher s stone")
    ),
    FranchiseCueRule(
        cues = listOf("phoenix", "umbridge", "dumbledore s army", "department of mysteries", "prophecy"),
        titleSubstrings = listOf("order of the phoenix")
    ),
    FranchiseCueRule(
        cues = listOf("half blood", "slughorn", "felix felicis", "astronomy tower", "snape kills dumbledore"),
        titleSubstrings = listOf("half blood prince")
    ),
    FranchiseCueRule(
        cues = listOf("battle of hogwarts", "snape s memories", "king s cross", "nagini", "elder wand"),
        titleSubstrings = listOf("deathly hallows part 2", "deathly hallows part ii")
    ),
    FranchiseCueRule(
        cues = listOf("deathly hallows", "gringotts", "dobby dies"),
        titleSubstrings = listOf("deathly hallows")
    ),
    // Lord of the Rings
    FranchiseCueRule(
        cues = listOf("you shall not pass", "balrog", "moria", "council of elrond", "boromir", "rivendell", "weathertop"),
        titleSubstrings = listOf("fellowship of the ring")
    ),
    FranchiseCueRule(
        cues = listOf("helm s deep", "helms deep", "isengard", "ents", "two towers"),
        titleSubstrings = listOf("two towers")
    ),
    FranchiseCueRule(
        cues = listOf("mount doom", "pelennor", "minas tirith", "shelob", "witch king", "for frodo", "black gate"),
        titleSubstrings = listOf("return of the king")
    ),
    // Star Wars
    FranchiseCueRule(
        cues = listOf("i am your father", "hoth", "dagobah", "cloud city", "bespin", "carbonite"),
        titleSubstrings = listOf("empire strikes back")
    ),
    FranchiseCueRule(
        cues = listOf("trench run", "cantina", "alderaan", "use the force"),
        titleSubstrings = listOf("a new hope")
    ),
    FranchiseCueRule(
        cues = listOf("ewok", "endor", "jabba", "sarlacc", "speeder bike", "rancor"),
        titleSubstrings = listOf("return of the jedi")
    ),
    FranchiseCueRule(
        cues = listOf("high ground", "mustafar", "order 66", "general grievous"),
        titleSubstrings = listOf("revenge of the sith")
    ),
    FranchiseCueRule(
        cues = listOf("podrace", "podracing", "duel of the fates", "darth maul"),
        titleSubstrings = listOf("phantom menace")
    ),
    // Dark Knight
    FranchiseCueRule(
        cues = listOf("why so serious", "joker", "pencil trick", "interrogation", "harvey dent", "two face", "ferry"),
        titleSubstrings = listOf("the dark knight")
    ),
    FranchiseCueRule(
        cues = listOf("bane", "pit", "catwoman", "stadium"),
        titleSubstrings = listOf("dark knight rises")
    ),
    // Avengers
    FranchiseCueRule(
        cues = listOf("avengers assemble", "portals", "i am iron man", "time heist"),
        titleSubstrings = listOf("endgame")
    ),
    FranchiseCueRule(
        cues = listOf("snap", "thanos snaps", "wakanda", "titan", "i don t feel so good"),
        titleSubstrings = listOf("infinity war")
    )
)
