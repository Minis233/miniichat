package com.miniichat.data

import kotlinx.serialization.Serializable

/**
 * A document template: the target structure the model has to fill. Selected per chat
 * (top bar chip / start screen); its skeleton and rules are appended to the system prompt.
 */
@Serializable
data class DocTemplate(
    val id: String,
    val name: String,
    val icon: String = "📄",
    /** One line shown in pickers. */
    val description: String = "",
    /** Default wiki folder for documents made with this template. */
    val folder: String = "",
    val tags: List<String> = emptyList(),
    /** Markdown skeleton: headings (and tables / task lists) in the required order. */
    val structure: String = "",
    /** Extra rules for this kind of document. */
    val instructions: String = "",
    val builtIn: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

object DocTemplates {
    const val NONE = ""

    fun defaults(): List<DocTemplate> = listOf(
        DocTemplate(
            id = "project_status",
            name = "Project status",
            icon = "📊",
            description = "Where the project stands: progress, risks, next steps",
            folder = "Projects",
            tags = listOf("project", "status"),
            builtIn = true,
            structure = """
                # <Project name> — Status <date>

                ## Summary
                <2–4 sentences: overall state, most important change since the last update>

                **Status:** 🟢 on track | 🟡 at risk | 🔴 blocked — <one-line reason>

                ## Goals & scope

                ## Progress since last update
                - …

                ## Milestones
                | Milestone | Due | Status |
                |---|---|---|

                ## Risks & issues
                | Risk / issue | Impact | Mitigation | Owner |
                |---|---|---|---|

                ## Decisions

                ## Next steps
                - [ ] <task> — <owner>, <due>

                ## Open questions
            """.trimIndent(),
            instructions = "Pick exactly one status light and justify it. Put every concrete to-do into Next steps as a " +
                "task with owner and due date when they were mentioned. Keep the summary readable for a manager."
        ),
        DocTemplate(
            id = "meeting_prep",
            name = "Meeting preparation",
            icon = "🗓️",
            description = "Agenda, goals, questions and materials before a meeting",
            folder = "Meetings",
            tags = listOf("meeting", "preparation"),
            builtIn = true,
            structure = """
                # Preparation: <meeting title>

                | | |
                |---|---|
                | Date / time | |
                | Location / link | |
                | Participants | |

                ## Goal of the meeting
                <what must be true after the meeting>

                ## Agenda
                | # | Topic | Time | Lead |
                |---|---|---|---|

                ## Background & context

                ## Points to raise / questions
                ### <agenda topic>
                - …

                ## Decisions needed

                ## To prepare / bring
                - [ ] …

                ## Sensitive topics & risks
            """.trimIndent(),
            instructions = "Group the points to raise under the agenda topic they belong to. " +
                "Phrase questions as questions. Suggest realistic time slots only if a total duration was given."
        ),
        DocTemplate(
            id = "meeting_minutes",
            name = "Meeting minutes",
            icon = "📝",
            description = "Who, what was discussed, decisions and action items",
            folder = "Meetings",
            tags = listOf("meeting", "minutes"),
            builtIn = true,
            structure = """
                # Minutes: <meeting title> — <date>

                | | |
                |---|---|
                | Date / time | |
                | Participants | |
                | Absent | |
                | Minutes by | |

                ## Agenda

                ## Discussion
                ### <topic>
                <summary of what was said, who said it when it matters>

                ## Decisions
                - …

                ## Action items
                | Task | Owner | Due |
                |---|---|---|

                ## Open issues

                ## Next meeting
            """.trimIndent(),
            instructions = "Dictated minutes are often recorded out of order: collect everything said about one topic under " +
                "that topic. A decision is only what was actually agreed; proposals go to Discussion or Open issues. " +
                "Every action item needs a task, an owner and a due date (write [?] if missing)."
        ),
        DocTemplate(
            id = "experiment_summary",
            name = "Experiment summary",
            icon = "🧪",
            description = "Aim, setup, procedure, results and conclusions of an experiment",
            folder = "Experiments",
            tags = listOf("experiment"),
            builtIn = true,
            structure = """
                # <Experiment title> — <date>

                ## Objective / hypothesis

                ## Materials & setup
                - …

                ## Procedure
                1. …

                ## Observations

                ## Results
                | Sample / condition | Measurement | Value | Unit |
                |---|---|---|---|

                ## Analysis

                ## Deviations & issues

                ## Conclusion

                ## Next steps
                - [ ] …
            """.trimIndent(),
            instructions = "Write the procedure in the order it was performed, not the order it was dictated. " +
                "Copy numbers and units exactly as stated; never invent values. Mark uncertain terms with [?]. " +
                "Describe photos factually (setups, gels, plots, instrument screens)."
        )
    )

    /**
     * Instruction block appended to the system prompt. Kept compact so small on-device
     * models can follow it too.
     */
    fun prompt(t: DocTemplate): String = buildString {
        append("\n\n---\nOUTPUT TEMPLATE: ").append(t.name).append('\n')
        append("Write the result as ONE Markdown document that follows this template: same sections, same order. ")
        append("Fill each section only with information from the user's input (text, dictation, photos). ")
        append("If a section has no information write \"—\"; mark uncertain items with [?]; never invent facts, names, dates or numbers. ")
        append("Write in the language of the user's input and translate the headings into that language. ")
        append("Replace the <placeholders>; drop table rows that would stay empty.\n")
        if (t.instructions.isNotBlank()) append(t.instructions.trim()).append('\n')
        if (t.folder.isNotBlank() || t.tags.isNotEmpty()) {
            append("Wiki frontmatter defaults: ")
            if (t.folder.isNotBlank()) append("folder: ").append(t.folder).append("  ")
            if (t.tags.isNotEmpty()) append("tags: [").append(t.tags.joinToString(", ")).append(']')
            append('\n')
        }
        append("<template>\n").append(t.structure.trim()).append("\n</template>\n")
    }
}
