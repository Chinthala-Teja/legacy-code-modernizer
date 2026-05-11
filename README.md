# Legacy Code Modernizer

A research-oriented AI-assisted software modernization framework designed to automate the migration of legacy Java applications from older Java versions (Java 8) to modern Long-Term Support (LTS) versions such as Java 17.

The framework integrates deterministic static-analysis-driven transformations with graph-aware Large Language Model (LLM) refactoring under strict validation and rollback guarantees to ensure functional correctness, test integrity, and build stability throughout the modernization pipeline.

---

# 🚀 Overview

Modern enterprise systems frequently depend on legacy Java codebases that contain deprecated APIs, outdated libraries, and obsolete programming constructs. Manual modernization of such systems is time-consuming, error-prone, and difficult to scale.

This project proposes a hybrid modernization framework that combines:

- Abstract Syntax Tree (AST) based static analysis
- Deterministic rule-based refactoring
- Multi-graph semantic code representation
- Graph-based Retrieval-Augmented Generation (RAG)
- LLM-assisted contextual modernization
- Automated build verification
- Safety guardrails against unsafe transformations
- Transactional rollback mechanisms

The framework is designed to modernize legacy applications while preserving:
- Functional behavior
- Business logic
- Test integrity
- Dependency consistency

---

# ✨ Key Contributions

## Hybrid Rule-Based and AI-Assisted Modernization
Combines deterministic transformation rules with context-aware LLM refactoring for handling both predictable and complex migration scenarios.

## Multi-Graph Program Representation
Constructs semantic program graphs including:
- AST Graph
- Call Graph
- Data Flow Graph
- Knowledge Graph
- Test Graph

These graphs provide structured contextual information for intelligent modernization.

## Graph-Aware Retrieval-Augmented Generation (RAG)
Enhances LLM reliability by injecting graph-derived semantic context into modernization prompts, reducing hallucination and preserving architectural consistency.

## Safety-Critical Guardrail Validation
Implements automated validation mechanisms to detect unsafe AI-generated modifications such as:
- Test deletion
- Assertion removal
- Disabled test cases
- Trivial always-passing assertions
- Removed mock verifications

## Atomic Rollback and Recovery
Provides session-scoped backup and rollback support to restore the original system state if post-transformation validation fails.

---

# 🏗️ System Architecture

```text
Legacy Java Codebase
        ↓
Static Analysis & Graph Construction
(AST, Call, Data Flow, Knowledge, Test Graphs)
        ↓
Deterministic Rule-Based Transformation Engine
        ↓
Graph-Aware LLM Refactoring Pipeline
        ↓
Build Validation & Guardrail Enforcement
        ↓
Rollback / Acceptance Decision
        ↓
Modernized Java 17 Compatible Codebase
```

---

# 🧠 Core Components

## Graph Intelligence Layer

Responsible for constructing and persisting semantic program representations.

### Components
- GraphPipelineOrchestrator
- CodeGraph
- GraphNode
- GraphEdge
- GraphStore
- RAGContextBuilder

### Responsibilities
- Program structure extraction
- Dependency analysis
- API usage tracking
- Test relationship modeling
- Context retrieval for LLM prompts

---

## Rule-Based Transformation Engine

### Implemented Rules
- Base64 Modernization Rule
- Date Modernization Rule
- JAXB Migration Rule

### Responsibilities
- Deterministic API replacement
- AST rewriting
- Dependency migration
- Import normalization
- Maven POM updates

---

## AI-Assisted Refactoring Layer

### Components
- AIClient
- RAGContextBuilder
- Feedback Loop Pipeline

### Responsibilities
- Context-aware modernization
- Complex transformation handling
- Iterative compile-error correction
- Dependency-aware refactoring

The framework utilizes GPT-4 through the GitHub Models API for intelligent code modernization.

---

## Validation and Safety Layer

### Components
- BuildRunner
- GuardrailValidator
- BackupManager

### Responsibilities
- Maven build verification
- Test integrity enforcement
- Unsafe transformation detection
- Rollback orchestration
- Transactional migration safety

---

# ⚙️ Technology Stack

| Category | Technology |
|---|---|
| Language | Java 17 |
| Build Tool | Maven |
| Parsing Framework | JavaParser |
| Serialization | Jackson |
| AI Integration | GitHub Models API |
| LLM | GPT-4o |
| XML Processing | DOM Parser |
| Graph Persistence | JSON-based Graph Store |

---

# 🔄 Implemented Modernization Scenarios

| Legacy Construct | Modern Equivalent |
|---|---|
| sun.misc.BASE64Encoder | java.util.Base64 |
| java.util.Date | java.time.LocalDateTime |
| javax.xml.bind | jakarta.xml.bind |
| Legacy Collections | Generic Collections |
| System.out.println | Structured Logging |

---

# 🛡️ Validation Strategy

The framework validates modernization correctness using:

- Maven compile verification
- Test-suite preservation analysis
- Assertion consistency checks
- Mock verification analysis
- Reward hacking detection
- Build-feedback-driven iterative correction

---

# 📊 Experimental Outcomes

Preliminary evaluation on legacy Java Maven repositories demonstrated:

- Significant reduction in compile-time migration errors
- Improved compatibility with Java 17+
- Reduced LLM hallucination through graph-aware prompting
- Successful interception of unsafe AI modifications via guardrail validation

---

# ⚠️ Current Limitations

- File-level processing introduces high token consumption
- Limited migration rule coverage
- Heuristic-based call graph resolution
- Limited repository-scale evaluation
- Hardcoded configuration paths in prototype implementation

---

# 🔮 Future Enhancements

Planned future work includes:

- Method-level transformation granularity
- JavaSymbolSolver integration
- Expanded rule registry for Java LTS migrations
- Human-in-the-loop review workflows
- Fine-tuned domain-specific migration models
- Multi-repository large-scale benchmarking
- Production-grade CLI and configuration support

---

# 🧪 How to Run

## Clone Repository

```bash
git clone https://github.com/your-username/graph-rag-java-modernizer.git
cd graph-rag-java-modernizer
```

---

## Configure GitHub Models API Token

### Linux / macOS

```bash
export GITHUB_TOKEN=your_token
```

### Windows

```cmd
set GITHUB_TOKEN=your_token
```

---

## Build Project

```bash
mvn clean install
```

---

## Run Migration Engine

```bash
mvn exec:java -Dexec.mainClass="com.migration.MigrationEngine"
```

---

# 📚 Research Domain

- Software Engineering
- AI-Assisted Software Modernization
- Program Analysis
- Automated Refactoring
- Legacy System Migration
- Graph-Based Retrieval-Augmented Generation (RAG)

---

# 👨‍💻 Authors

- Chinthala Teja
- Karanam Udaykiran
- Veeramreddy Ramakrishna Reddy

National Institute of Technology Calicut

Project Supervisor:
Dr. Shweta

---

# 📄 Academic Context

This project was developed as part of a research-oriented software engineering initiative focused on safe and intelligent modernization of legacy enterprise systems using hybrid neuro-symbolic approaches.

