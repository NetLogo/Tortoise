// (C) Uri Wilensky. https://github.com/NetLogo/Tortoise

package org.nlogo.tortoise.compiler

import
  org.nlogo.{ core, parse },
    core.{
      AgentKind,
      CompilerException,
      FrontEndInterface,
      Model,
      ProcedureDefinition,
      Program,
      SourceWrapping,
      StructureResults,
      Widget
    },
      FrontEndInterface.{ ProceduresMap, NoProcedures },
    parse.FrontEnd

import
  org.nlogo.tortoise.compiler.utils.{ NonEmptyList, Validation },
    Validation.{ ValidationOps, ValidationNel }

import scala.util.control.NonFatal

import CompilerFlags.WidgetPropagation
import TortoiseSymbol.JsStatement

// there are four main entry points here:
//   compile{Reporter, Commands}
// take NetLogo, return JavaScript.
//   compileProcedures
// takes NetLogo, returns a "Compilation", which can be sent to
//    toJS
//  which takes a Compilation and returns JavaScript

// The division between compileProcedures and toJS makes it easier for clients, such as
// Galapagos, to deal with compiled components which are *not* procedures,
// things like widgets, plots, and interface initialization. compileProcedures will raise
// an error if the procedures cannot be compiled, if other components cannot be compiled,
// those components will contain (or be) a failed validation. toJS translates the
// entire Compilation into a ready-to-execute JavaScript model. We separate these
// functions in order to allow non-critical compilation concerns to fail while still
// allowing procedure compilation to succeed. We return those failures in order to allow
// Galapagos to make a decision about how to behave when a part of compilation fails.
// RG 6/17/2015

// the dependencies between the classes in this package are as follows:
// - Compiler calls Handlers
// - Handlers calls Prims
// - Prims calls back to Handlers
class Compiler {

  self =>

  private val prims:    Prims    = new Prims    { lazy val handlers = self.handlers }
  private val handlers: Handlers = new Handlers { lazy val prims    = self.prims }

  val extensionManager: NLWExtensionManager = new NLWExtensionManager()

  val frontEnd: FrontEndInterface = FrontEnd

  def toJS(result:           Compilation)
    (implicit compilerFlags: CompilerFlags = CompilerFlags.Default): String = {

    import result.model

    val cesError          = (ces: NonEmptyList[CompilerException]) =>
      s"""modelConfig.dialog.notify("Error(s) in interface global init: ${ces.map(_.getMessage).toList.mkString(", ")}")"""
    val globalCommands    = (v: ValidationNel[CompilerException, String]) => v.fold(cesError, identity)
    val init              = new RuntimeInit(
      result.program
    , result.widgets
    , model
    , extensionManager.importedExtensions.toSet
    , compilerFlags.onTickCallback
    ).init
    val plotConfig        = PlotCompiler.formatPlots(result.widgets)
    val procedures        = ProcedureCompiler.formatProcedures(result.compiledProcedures)
    val interfaceGlobalJs = result.interfaceGlobalCommands.map(globalCommands).mkString("\n")

    val interfaceInit     = JsStatement("interfaceInit", interfaceGlobalJs, Seq("world", "procedures", "modelConfig"))
    val globalModelConfig = JsStatement("global.modelConfig", Polyfills.content)
    TortoiseLoader.integrateSymbols(
         init
      ++ plotConfig
      :+ procedures
      :+ globalModelConfig
      :+ resolveModelConfig
      :+ interfaceInit
    )

  }

  def plotsToJS(widgets: Seq[CompiledWidget]): String = {
    val globalModelConfig = JsStatement("global.modelConfig", Polyfills.content)
    TortoiseLoader.integrateSymbols(
         PlotCompiler.formatPlots(widgets)
      :+ globalModelConfig
      :+ resolveModelConfig
    )
  }

  def compileReporter(
    logo:          String,
    oldProcedures: ProceduresMap = NoProcedures,
    program:       Program       = Program.empty()
  )(implicit compilerFlags: CompilerFlags = CompilerFlags.Default): String =
    compile(logo, commands = false, oldProcedures, program)

  def compileCommands(
    logo:          String,
    oldProcedures: ProceduresMap = NoProcedures,
    program:       Program       = Program.empty()
  )(implicit compilerFlags: CompilerFlags = CompilerFlags.Default): String =
    compile(logo, commands = true, oldProcedures, program)

  def compileRawCommands(
    logo:          String,
    oldProcedures: ProceduresMap = NoProcedures,
    program:       Program       = Program.empty()
  )(implicit compilerFlags: CompilerFlags = CompilerFlags.Default): String =
    compile(logo, commands = true, oldProcedures, program, true)

  def compileProceduresIncremental(
    logo:          String,
    oldProcedures: ProceduresMap = NoProcedures,
    program:       Program       = Program.empty(),
    overriding:    Seq[String]   = Seq()
  )(implicit compilerFlags: CompilerFlags = CompilerFlags.Default): String = {

    extensionManager.retainExtensionsOnNextCompile()

    val (defs, _): (Seq[ProcedureDefinition], StructureResults) =
      frontEnd.frontEnd(
          logo
        , program          = program
        , oldProcedures    = oldProcedures.filter({ case (name, _) => !overriding.contains(name) })
        , extensionManager = extensionManager
        , subprogram       = false
      )

    implicit val context   = CompilerContext()
    val compiledProcedures = new ProcedureCompiler(handlers).compileProcedures(defs)

    ProcedureCompiler.formatProcedureBodies(compiledProcedures)

  }

  def compileMoreProcedures(
    model:         Model,
    program:       Program,
    oldProcedures: ProceduresMap
  ): (Seq[ProcedureDefinition], Program, ProceduresMap) = {

    val (defs, results): (Seq[ProcedureDefinition], StructureResults) =
      frontEnd.frontEnd(
          model.code
        , program          = program
        , oldProcedures    = oldProcedures
        , extensionManager = extensionManager
        , subprogram       = false
      )

    (defs, results.program, results.procedures)

  }

  def compileProcedures(model: Model)(implicit compilerFlags: CompilerFlags): Compilation = {

    val (procedureDefs, program, procedures) =
      {
        val prog  = Program.empty().copy(interfaceGlobals = model.interfaceGlobals)
        val procs = FrontEndInterface.NoProcedures
        compileMoreProcedures(model, prog, procs)
      }

    implicit val context   = CompilerContext()
    val compiledProcedures = new ProcedureCompiler(handlers).compileProcedures(procedureDefs)

    val compiledWidgets =
      {
        val flags             = compilerFlags.copy(propagationStyle = WidgetPropagation)
        val batch             = compileWidgetBatch(model.widgets, procedures, program, flags)
        val compileStoppable  = (s: String) => batch.commands.getOrElse(s, compileCommands(s, procedures, program)(using flags))
        val compileReporterB  = (s: String) => batch.reporters.getOrElse(s, compileReporter(s, procedures, program))
        val compileStoppableV = validate(compileStoppable) andThen (_.left.map(_.map(ex => ex: Exception)))
        val compileReporterV  = validate(compileReporterB) andThen (_.left.map(_.map(ex => ex: Exception)))
        new WidgetCompiler(compileStoppableV, compileReporterV).compileWidgets(model.widgets)
      }

    val interface =
      {
        val validatedCompileCommand = validate(s => compileRawCommands(s, procedures, program))
        model.interfaceGlobalCommands.map(validatedCompileCommand)
      }

    Compilation(compiledProcedures, compiledWidgets, interface, model, procedures, program)

  }

  private def validate(compileFunc: String => String)(arg: String): CompiledModel.CompileResult[String] = {
    try compileFunc(arg).successNel[CompilerException]
    catch {
      case ex: CompilerException => ex.failureNel[String]
    }
  }

  def compileRunProcedure(code: String, oldProcedures: ProceduresMap, program: Program, isReporter: Boolean,
                          sourceOffset: Int = 0)
    (implicit compilerFlags: CompilerFlags): String = {

    val (defs, _) =
      SourceRebaser.rebasing(sourceOffset) {
        frontEnd.frontEnd(
            code
          , oldProcedures    = oldProcedures
          , program          = program
          , extensionManager = extensionManager
        )
      }

    val pd = SourceRebaser(MultiAssignTransformer(
      if (compilerFlags.optimizationsEnabled)
        Optimizer(defs.head)
      else
        defs.head
    ), sourceOffset)

    implicit val context =
      CompilerContext(agentContext = AgentContext.fromAgentClassString(pd.procedure.agentClassString))
    implicit val procContext = ProcedureContext(false, Seq())
    if (isReporter) {
      // The last statement is the `report`; anything before it is the agent-context hint.
      handlers.reporter(pd.statements.stmts.last.args(0))
    } else {
      handlers.commands(pd.statements)
    }

  }

  // How this works:
  // - the header/footer stuff wraps the code in `to` or `to-report`
  // - the compile returns a Seq, whose head is a ProcedureDefinition
  //   containing some Statements (the procedure body)
  // - in the reporter case, the procedure body starts with the
  //   `__observer-code` command followed by the `report` command, so the
  //   actual reporter is the first (and only) argument to `report`

  private def compile(
    logo:          String,
    commands:      Boolean,
    oldProcedures: ProceduresMap,
    program:       Program,
    raw:           Boolean = false
  )(implicit compilerFlags: CompilerFlags): String = {

    val header  = SourceWrapping.getHeader(AgentKind.Observer, commands)
    val footer  = SourceWrapping.getFooter(commands)
    val wrapped = s"$header$logo$footer"

    val (defs, _) =
      SourceRebaser.rebasing(header.length) {
        frontEnd.frontEnd(
            wrapped
          , oldProcedures    = oldProcedures
          , program          = program
          , extensionManager = extensionManager
        )
      }

    generate(defs.head, commands, raw, header.length)

  }

  private def generate(definition: ProcedureDefinition, commands: Boolean, raw: Boolean, offset: Int)
    (implicit compilerFlags: CompilerFlags): String = {

    implicit val procContext = ProcedureContext(!raw, Seq())

    val pd = SourceRebaser(MultiAssignTransformer(
      if (compilerFlags.optimizationsEnabled)
        Optimizer(definition)
      else
        definition
    ), offset)

    implicit val context =
      CompilerContext(agentContext = AgentContext.fromAgentClassString(pd.procedure.agentClassString))

    if (commands)
      handlers.commands(pd.statements)
    else
      handlers.reporter(pd.statements.stmts(1).args(0))

  }

  private[compiler] case class WidgetBatch(commands: Map[String, String], reporters: Map[String, String])

  // This is an optimization for compilation speed.  Instead of compiling each widget one at a time, we batch them together.
  // -Jeremy B December 2026
  private[compiler] def compileWidgetBatch(widgets: Seq[Widget], oldProcedures: ProceduresMap, program: Program, commandFlags: CompilerFlags)
    (implicit compilerFlags: CompilerFlags): WidgetBatch = {

    val (commandSources, reporterSources) = WidgetCompiler.sources(widgets)
    val snippets =
      (commandSources.map((_, true)) ++ reporterSources.map((_, false))).zipWithIndex.map {
        case ((logo, commands), i) => WidgetSnippet(logo, commands, s"__tortoise-widget-$i")
      }
    val starts = snippets.scanLeft(0)( (start, snippet) => start + snippet.wrapped.length + 1 )

    val compiled =
      parseWidgetBatch(snippets, oldProcedures, program).toSeq.flatMap {
        (defs) =>
          snippets.lazyZip(defs).lazyZip(starts).flatMap {
            (snippet, pd, start) =>
              val flags = if (snippet.commands) commandFlags else compilerFlags
              try Some(snippet -> generate(pd, snippet.commands, raw = false, start + snippet.header.length)(using flags))
              catch { case _: CompilerException => None }
          }
      }

    WidgetBatch(
      compiled.collect { case (snippet, js) if  snippet.commands => snippet.logo -> js }.toMap
    , compiled.collect { case (snippet, js) if !snippet.commands => snippet.logo -> js }.toMap
    )

  }

  private case class WidgetSnippet(logo: String, commands: Boolean, name: String) {
    val header  = SourceWrapping.getHeader(AgentKind.Observer, commands).replaceFirst("__evaluator", name)
    val wrapped = s"$header$logo${SourceWrapping.getFooter(commands)}"
  }

  private def parseWidgetBatch(snippets: Seq[WidgetSnippet], oldProcedures: ProceduresMap, program: Program)
    : Option[Seq[ProcedureDefinition]] =
    if (snippets.isEmpty)
      None
    else
      try {
        val source    = snippets.map(_.wrapped).mkString("\n")
        val (defs, _) = frontEnd.frontEnd(source, oldProcedures = oldProcedures, program = program, extensionManager = extensionManager)
        // A snippet with an `end` in it could sneak its own procedures in, so make sure we got back exactly ours.
        val namesMatch =
          defs.length == snippets.length &&
            defs.zip(snippets).forall { case (pd, snippet) => pd.procedure.name.equalsIgnoreCase(snippet.name) }
        if (namesMatch) Some(defs) else None
      } catch {
        case NonFatal(_) => None
      }

  private def resolveModelConfig: JsStatement = {
    val js =
      """var modelConfig =
        |  (
        |    (typeof global !== "undefined" && global !== null) ? global :
        |    (typeof window !== "undefined" && window !== null) ? window :
        |    {}
        |  ).modelConfig || {};""".stripMargin
    JsStatement("modelConfig", js, Seq("global.modelConfig"))
  }

}
