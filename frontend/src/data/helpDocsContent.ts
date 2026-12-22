export interface HelpDocCategory {
  id:
    | 'getting-started'
    | 'workspace-management'
    | 'collaborative-development'
    | 'realtime-communication'
    | 'account-and-profile'
    | 'troubleshooting-faq'
  letter: 'A' | 'B' | 'C' | 'D' | 'E' | 'F'
  title: string
  description: string
}

export interface HelpDocSection {
  heading: string
  paragraphs: string[]
  bullets?: string[]
  code?: {
    label: string
    snippet: string
  }
}

export interface HelpDocTopic {
  slug: string
  categoryId: HelpDocCategory['id']
  title: string
  summary: string
  readTime: string
  keywords: string[]
  steps?: string[]
  sections: HelpDocSection[]
  relatedSlugs: string[]
  appLink?: {
    label: string
    to: string
  }
}

export const HELP_DOC_CATEGORIES: ReadonlyArray<HelpDocCategory> = [
  {
    id: 'getting-started',
    letter: 'A',
    title: 'Getting Started',
    description:
      'Platform overview, account setup, JWT login sessions, Dashboard navigation, and creating or joining workspaces.',
  },
  {
    id: 'workspace-management',
    letter: 'B',
    title: 'Workspace Management',
    description:
      'Workspace settings, inviting collaborators, understanding OWNER/ADMIN/MEMBER/VIEWER roles, and leaving workspaces.',
  },
  {
    id: 'collaborative-development',
    letter: 'C',
    title: 'Collaborative Development',
    description:
      'Files and folders, Monaco Editor preferences, Yjs CRDT editing, live cursors, code execution, and revision history.',
  },
  {
    id: 'realtime-communication',
    letter: 'D',
    title: 'Real-Time Communication',
    description:
      'WebSocket/STOMP architecture, Redis Pub/Sub cross-instance routing, heartbeats, and WebSocket Protocol Diagnostics.',
  },
  {
    id: 'account-and-profile',
    letter: 'E',
    title: 'Account & Profile',
    description:
      'Updating display name and bio, uploading and managing profile photos, password security, and session revocation.',
  },
  {
    id: 'troubleshooting-faq',
    letter: 'F',
    title: 'Troubleshooting & FAQ',
    description:
      'Fixing connection drops, stalled sync indicators, Redis authentication errors, permission issues, and login recovery.',
  },
]

export const HELP_DOC_TOPICS: ReadonlyArray<HelpDocTopic> = [
  {
    slug: 'introduction-to-sync-engine',
    categoryId: 'getting-started',
    title: 'Introduction to Sync Engine',
    summary:
      'Overview of the collaborative IDE architecture: React + Monaco + Yjs CRDT frontend paired with Spring Boot, MongoDB, Redis, and Docker execution.',
    readTime: '3 min read',
    keywords: ['architecture', 'overview', 'yjs', 'crdt', 'mongodb', 'redis', 'docker', 'stomp'],
    appLink: { label: 'Go to Dashboard', to: '/dashboard' },
    relatedSlugs: ['creating-account-and-signing-in', 'dashboard-and-navigation', 'websocket-stomp-overview'],
    sections: [
      {
        heading: 'How Sync Engine Works',
        paragraphs: [
          'Sync Engine is a distributed real-time collaborative coding environment. Every collaborative workspace stores durable metadata, files, CRDT snapshots, revision history, chat messages, and activity logs in MongoDB.',
          'Concurrent edits inside the Monaco Editor are synchronized through Yjs CRDT (Y.Doc and y-monaco MonacoBinding), persisted to IndexedDB for offline resilience, and streamed across connected clients over authenticated STOMP WebSockets.',
        ],
        bullets: [
          'Frontend: React 19, TypeScript, Vite, Tailwind CSS, Monaco Editor, TanStack Query, Zustand, and Yjs.',
          'Backend: Java 21, Spring Boot, Spring Security (JWT + HttpOnly refresh cookie), WebSocket/STOMP, and MongoDB.',
          'Distributed Coordination: Redis Pub/Sub routes collaboration, presence, activity, chat, and notifications across backend instances.',
          'Sandboxed Code Execution: Isolated Docker containers run Java 21, Python 3.12, C++ (GCC 14), and JavaScript (Node 22).',
        ],
      },
    ],
  },
  {
    slug: 'creating-account-and-signing-in',
    categoryId: 'getting-started',
    title: 'Creating an Account & Signing In',
    summary:
      'Registering a developer handle, password requirements, and how JWT access tokens and HttpOnly refresh cookies maintain sessions.',
    readTime: '2 min read',
    keywords: ['register', 'login', 'jwt', 'refresh', 'cookie', 'password', 'session', 'auth'],
    appLink: { label: 'Account Settings', to: '/settings' },
    relatedSlugs: ['dashboard-and-navigation', 'password-sessions-and-logout'],
    steps: [
      'Open the Registration page (/register) and provide a unique username handle, valid email address, and password.',
      'Use at least 8 characters including at least one letter and one number for your password.',
      'Sign in at /login with your email and password. Sync Engine stores your short-lived JWT access token in memory and sets an HttpOnly sync_refresh_token cookie.',
      'On page refresh, Sync Engine automatically invokes /api/v1/auth/refresh to restore your authenticated session without re-entering credentials.',
    ],
    sections: [
      {
        heading: 'Immutable Username Handles',
        paragraphs: [
          'Your @username handle is permanently bound to your account so collaborators can mention you in chat, search for you in workspace sharing, and audit workspace activity logs reliably.',
          'You can change your human-readable Display Name and Profile Photo anytime under Settings -> Account.',
        ],
      },
    ],
  },
  {
    slug: 'dashboard-and-navigation',
    categoryId: 'getting-started',
    title: 'Dashboard Overview & Global Search',
    summary:
      'Understanding Workspace Overview counters, Continue working, Recent workspaces, Recent activity, notifications, and Ctrl+K Global Search.',
    readTime: '3 min read',
    keywords: ['dashboard', 'search', 'ctrl+k', 'notifications', 'activity', 'continue working'],
    appLink: { label: 'Open Dashboard', to: '/dashboard' },
    relatedSlugs: ['creating-and-joining-workspaces', 'introduction-to-sync-engine'],
    sections: [
      {
        heading: 'Dashboard Sections',
        paragraphs: [
          'Your Dashboard summarizes real workspace data from MongoDB without synthetic metrics:',
        ],
        bullets: [
          'Your Workspace Overview: Displays Total Workspaces, Owned Workspaces, and Shared Workspaces accessible to your account.',
          'Continue working: Highlights your most recently updated workspace with one-click navigation into Workspace Details or the Code Editor.',
          'Recent workspaces & Recent activity: Shows your top 4 recently updated workspaces alongside the latest workspace audit events.',
        ],
      },
      {
        heading: 'Keyboard Shortcuts & Navbar Tools',
        paragraphs: [
          'Press Ctrl+K (or Cmd+K on macOS) or click the Search bar in the top navigation bar to launch permission-aware Global Search across accessible workspaces, files, folders, and workspace collaborators.',
          'The Notification bell updates live via STOMP/Redis when workspaces are shared, members join, invitations arrive, or collaborators send chat messages.',
        ],
      },
    ],
  },
  {
    slug: 'creating-and-joining-workspaces',
    categoryId: 'getting-started',
    title: 'Creating & Joining Workspaces',
    summary:
      'Start a new collaborative coding workspace or accept workspace shares and invitations in Shared with me.',
    readTime: '2 min read',
    keywords: ['create workspace', 'join', 'shared with me', 'invitation', 'accept'],
    appLink: { label: 'Open Workspaces', to: '/workspaces' },
    relatedSlugs: ['workspace-roles-and-permissions', 'leaving-a-workspace'],
    steps: [
      'Click Create workspace on the Dashboard or Workspaces page, provide a workspace name and optional description, and submit.',
      'Open Shared with me (/shared) from the sidebar to review pending invitations sent by other developers and workspaces already shared with you.',
      'Click Accept on an invitation to join the workspace immediately and unlock file/editor access.',
    ],
    sections: [
      {
        heading: 'Workspace Defaults',
        paragraphs: [
          'Under Settings -> Workspace, you can configure default invite roles, starter language, and whether confirmation prompts appear before deletions.',
        ],
      },
    ],
  },
  {
    slug: 'workspace-settings-and-members',
    categoryId: 'workspace-management',
    title: 'Workspace Settings, Members & Invitations',
    summary:
      'Manage collaborator memberships, search users cleanly, send invitations or share directly, and update workspace metadata.',
    readTime: '3 min read',
    keywords: ['workspace settings', 'members', 'invite', 'share', 'owner', 'admin', 'delete workspace'],
    appLink: { label: 'View Workspaces', to: '/workspaces' },
    relatedSlugs: ['workspace-roles-and-permissions', 'leaving-a-workspace'],
    sections: [
      {
        heading: 'Adding Collaborators',
        paragraphs: [
          'Owners and Admins can click Share workspace on Workspace Details or the Share button in the Editor toolbar.',
          'You can either invite a user (which delivers an invitation they accept/reject on /shared) or share directly with an existing registered user so they join immediately and receive a notification.',
        ],
      },
      {
        heading: 'Updating or Deleting a Workspace',
        paragraphs: [
          'Workspace Owners can rename a workspace, update its description, or permanently delete the workspace in the Workspace Settings / Membership & Danger Zone section.',
          'Deleting a workspace removes all workspace files and immediately revokes editor access for all connected collaborators.',
        ],
      },
    ],
  },
  {
    slug: 'workspace-roles-and-permissions',
    categoryId: 'workspace-management',
    title: 'Roles & Permissions (OWNER, ADMIN, MEMBER, VIEWER)',
    summary:
      'Exact capability matrix enforced by the Sync Engine backend and reflected in the UI across every workspace role.',
    readTime: '3 min read',
    keywords: ['roles', 'permissions', 'owner', 'admin', 'member', 'viewer', 'read-only'],
    appLink: { label: 'Shared with me', to: '/shared' },
    relatedSlugs: ['workspace-settings-and-members', 'leaving-a-workspace', 'troubleshooting-permissions-and-auth'],
    sections: [
      {
        heading: 'Role Capabilities',
        paragraphs: [
          'Workspace authorization is validated on every REST endpoint, STOMP subscription, CRDT update, and code execution request:',
        ],
        bullets: [
          'OWNER: Full control — rename or delete the workspace, manage all members and roles, invite/share, create/edit/delete files, execute code, and restore revisions.',
          'ADMIN: Manage members (except changing/removing OWNER), send/revoke invitations, edit files, execute code, and restore revisions.',
          'MEMBER: Create, rename, edit, and run files, restore revisions, and collaborate in workspace chat and real-time editor sessions.',
          'VIEWER: Read-only access — inspect files, follow real-time edits, and view chat/history, while file mutations, CRDT writes, and code execution are blocked cleanly on both UI and backend.',
        ],
      },
    ],
  },
  {
    slug: 'leaving-a-workspace',
    categoryId: 'workspace-management',
    title: 'Leaving a Workspace',
    summary:
      'How collaborators safely remove themselves from a shared workspace using Membership & Danger Zone.',
    readTime: '2 min read',
    keywords: ['leave workspace', 'danger zone', 'remove access', 'ownership'],
    appLink: { label: 'Shared with me', to: '/shared' },
    relatedSlugs: ['workspace-roles-and-permissions', 'workspace-settings-and-members'],
    steps: [
      'Open the workspace details page (/workspaces/:workspaceId) for a workspace where your role is ADMIN, MEMBER, or VIEWER.',
      'Scroll to the Membership & Danger Zone card on the right column.',
      'Click Leave workspace and confirm the dialog. Leaving immediately revokes access until an OWNER or ADMIN invites or adds you back.',
    ],
    sections: [
      {
        heading: 'Workspace Owners',
        paragraphs: [
          'Owners cannot leave a workspace directly via Leave workspace without deleting the workspace in Membership & Danger Zone.',
        ],
      },
    ],
  },
  {
    slug: 'editor-files-and-folders',
    categoryId: 'collaborative-development',
    title: 'Editor, Files, Folders, History & Code Execution',
    summary:
      'Manage repository trees, customize Monaco Editor settings, run code in Docker sandboxes, and inspect/restore revision history.',
    readTime: '4 min read',
    keywords: ['monaco', 'files', 'folders', 'run code', 'docker', 'terminal', 'stdin', 'revision history', 'restore'],
    appLink: { label: 'Editor Preferences', to: '/settings?tab=editor' },
    relatedSlugs: ['realtime-yjs-cursors-and-presence', 'troubleshooting-sync-and-websocket'],
    sections: [
      {
        heading: 'Files & Folders Explorer',
        paragraphs: [
          'Inside the collaborative editor (/workspaces/:workspaceId/editor), use the Explorer sidebar to create files, create nested folders, rename items, or delete files. File tree changes broadcast immediately to all connected workspace participants.',
        ],
      },
      {
        heading: 'Monaco Preferences & Sandboxed Execution',
        paragraphs: [
          'Tune font size, tab width, word wrap, minimap, line numbers, auto-save interval, cursor style, and bracket pair colorization in Settings -> Editor.',
          'Authorized workspace editors (OWNER/ADMIN/MEMBER) can click Run to execute Java, Python, C++, or JavaScript inside isolated, resource-capped Docker containers with interactive terminal STDIN/STDOUT streaming.',
        ],
      },
      {
        heading: 'Revision History & Restoration',
        paragraphs: [
          'Open History in the editor toolbar to inspect durable document snapshots, compare differences line-by-line between versions, and restore previous revisions cleanly into the active Yjs collaborative document.',
        ],
      },
    ],
  },
  {
    slug: 'realtime-yjs-cursors-and-presence',
    categoryId: 'collaborative-development',
    title: 'Yjs CRDT Sync, Collaborator Presence & Live Cursors',
    summary:
      'How Sync Engine merges simultaneous edits conflict-free and tracks active viewers, cursors, and offline edits.',
    readTime: '4 min read',
    keywords: ['yjs', 'crdt', 'cursors', 'selections', 'presence', 'collaborators', 'offline', 'indexeddb', 'saved'],
    relatedSlugs: ['editor-files-and-folders', 'websocket-stomp-overview', 'troubleshooting-sync-and-websocket'],
    sections: [
      {
        heading: 'Conflict-Free Editing Lifecycle',
        paragraphs: [
          'Every open file binds a Y.Doc shared Y.Text("content") instance to the Monaco model using MonacoBinding. Local keystrokes apply immediately in the browser and emit binary Yjs updates over STOMP.',
          'When connectivity drops or reloads happen mid-edit, pending Yjs updates persist safely inside IndexedDB and replay automatically upon WebSocket reconnection.',
        ],
      },
      {
        heading: 'Presence, Viewing Counts & Live Cursors',
        paragraphs: [
          'The Collaborators sidebar lists every active workspace participant along with their status and currently opened document.',
          'Remote cursor positions and text selections render with per-user color overlays inside Monaco while viewing the same file. Privacy toggles under Settings -> Privacy & Security let you hide your online presence or active document if desired.',
        ],
      },
    ],
  },
  {
    slug: 'websocket-stomp-overview',
    categoryId: 'realtime-communication',
    title: 'WebSocket, STOMP Messaging & Protocol Diagnostics',
    summary:
      'Inspect live STOMP connections, room memberships, heartbeat timing, and exponential-backoff reconnection behavior.',
    readTime: '3 min read',
    keywords: ['websocket', 'stomp', 'diagnostics', 'connection id', 'heartbeat', 'reconnect', 'frames'],
    relatedSlugs: ['redis-distributed-pubsub', 'troubleshooting-sync-and-websocket'],
    sections: [
      {
        heading: 'Authenticated STOMP Transport',
        paragraphs: [
          'The frontend opens a single shared STOMP-over-WebSocket connection to /ws authenticated with your Bearer JWT.',
          'Heartbeat frames run every 15 seconds. If the network disconnects, WebSocketClient schedules automatic reconnects with exponential backoff and reconciles authoritative server state once reconnected.',
        ],
      },
      {
        heading: 'Using WebSocket Protocol Diagnostics',
        paragraphs: [
          'Open any Workspace Details page (/workspaces/:workspaceId) and expand Open Console in the WebSocket Protocol Diagnostics card to inspect:',
        ],
        bullets: [
          'User, unique Connection ID, Reconnect attempts, and Last activity timestamp in a single diagnostic strip.',
          'Live STOMP connect/disconnect/ping controls and room join/leave testing.',
          'Real-time trace of received protocol frames with payload JSON.',
        ],
      },
    ],
  },
  {
    slug: 'redis-distributed-pubsub',
    categoryId: 'realtime-communication',
    title: 'Redis Pub/Sub & Multi-Instance Coordination',
    summary:
      'How Redis Pub/Sub distributes collaboration updates, presence, chat, notifications, and activity events across backend nodes.',
    readTime: '3 min read',
    keywords: ['redis', 'pubsub', 'multi-instance', 'presence', 'cluster', 'lettuce'],
    relatedSlugs: ['websocket-stomp-overview', 'troubleshooting-sync-and-websocket'],
    sections: [
      {
        heading: 'Role of Redis vs MongoDB',
        paragraphs: [
          'Sync Engine strictly separates durable storage from ephemeral distributed coordination: MongoDB Atlas holds all permanent documents, snapshots, users, photos, notifications, and activity logs, while Redis distributes real-time events across backend instances.',
        ],
        bullets: [
          'Distributed channels under prefix sync-engine:v1 route workspace sharing, notifications, chat messages, presence updates, and activity events.',
          'If Redis is disabled or temporarily unreachable, single-instance local STOMP delivery continues working automatically without blocking editing or persistence.',
        ],
      },
    ],
  },
  {
    slug: 'profile-information-and-photos',
    categoryId: 'account-and-profile',
    title: 'Profile Information & Photo Management',
    summary:
      'Customize your display name and developer bio, or upload, update, and remove your circular profile photo across the app.',
    readTime: '3 min read',
    keywords: ['profile photo', 'upload', 'avatar', 'jpg', 'png', 'webp', 'display name', 'bio', 'navbar'],
    appLink: { label: 'Open Account Settings', to: '/settings?tab=account' },
    relatedSlugs: ['password-sessions-and-logout', 'creating-account-and-signing-in'],
    steps: [
      'Open Settings -> Account from the sidebar or navbar account menu.',
      'Click Choose photo (or Change photo), select a JPG, JPEG, PNG, or WebP file up to 2 MB, and review the circular preview.',
      'Click Upload photo (or Update photo). The backend verifies the image format and magic bytes, stores it durably in MongoDB GridFS, updates your user profile, and cleans up your old photo automatically.',
      'Your new circular photo appears immediately in Settings, the top navbar, and the sidebar without requiring logout or reload.',
    ],
    sections: [
      {
        heading: 'Removing Your Profile Photo',
        paragraphs: [
          'Click Remove photo anytime to delete the stored image and revert cleanly to your circular initials badge.',
        ],
      },
    ],
  },
  {
    slug: 'password-sessions-and-logout',
    categoryId: 'account-and-profile',
    title: 'Password Security, Active Sessions & Logout',
    summary:
      'Change your password securely, review active browser/device sessions, revoke compromised sessions, and sign out safely.',
    readTime: '3 min read',
    keywords: ['password', 'change password', 'sessions', 'revoke', 'logout', 'sign out', 'privacy'],
    appLink: { label: 'Open Privacy & Security', to: '/settings?tab=privacy' },
    relatedSlugs: ['profile-information-and-photos', 'creating-account-and-signing-in'],
    sections: [
      {
        heading: 'Changing Password & Revoking Sessions',
        paragraphs: [
          'In Settings -> Privacy & Security, you can update your password (which rotates your session token cleanly and revokes other refresh sessions) or inspect and individually revoke active sessions.',
        ],
      },
      {
        heading: 'Offline-Safe Logout',
        paragraphs: [
          'When clicking Sign out in the sidebar or navbar dropdown, Sync Engine checks IndexedDB for unsynced offline edits. If pending operations exist, a confirmation prompt preserves local offline recovery data so work is never lost.',
        ],
      },
    ],
  },
  {
    slug: 'troubleshooting-sync-and-websocket',
    categoryId: 'troubleshooting-faq',
    title: 'Troubleshooting Connection, Sync & Redis Issues',
    summary:
      'Step-by-step checks when live edits stall, WebSocket disconnects, or Redis reports connectivity or authentication errors.',
    readTime: '4 min read',
    keywords: ['troubleshooting', 'faq', 'not syncing', 'pending', 'redis', 'auth_error', 'websocket failed'],
    relatedSlugs: ['websocket-stomp-overview', 'redis-distributed-pubsub', 'realtime-yjs-cursors-and-presence'],
    sections: [
      {
        heading: '1. Real-Time Edits Not Appearing Between Users',
        paragraphs: [
          'Check the top toolbar badge in the Editor: ensure it displays Connected and Synchronized.',
          'Verify both clients opened the exact same workspace ID and file tab. If a user is offline or reconnecting, edits queue safely under Persistence pending and flush automatically once STOMP reconnects.',
        ],
      },
      {
        heading: '2. Redis Connectivity / AUTH_ERROR',
        paragraphs: [
          'If backend startup logs show [AUTH_ERROR] WRONGPASS or connection timeouts from RedisRecoveryCoordinator, verify REDIS_HOST, REDIS_PORT, REDIS_USERNAME, REDIS_PASSWORD, and REDIS_SSL_ENABLED in your environment configuration.',
          'Single-instance STOMP collaboration and MongoDB persistence remain active even when Redis coordination is degraded.',
        ],
      },
      {
        heading: '3. WebSocket Diagnostics Verification',
        paragraphs: [
          'Open Workspace Details -> WebSocket Protocol Diagnostics -> Open Console and click Send Ping to verify active bidirectional STOMP frame delivery and observe live Last activity timestamps.',
        ],
      },
    ],
  },
  {
    slug: 'troubleshooting-permissions-and-auth',
    categoryId: 'troubleshooting-faq',
    title: 'Troubleshooting Permissions, Uploads & Auth Errors',
    summary:
      'Common causes of 401/403 errors, read-only editor mode, workspace access loss, and rejected profile photo uploads.',
    readTime: '3 min read',
    keywords: ['401', '403', 'forbidden', 'unauthorized', 'viewer', 'upload error', 'size', 'format'],
    relatedSlugs: ['workspace-roles-and-permissions', 'profile-information-and-photos'],
    sections: [
      {
        heading: 'Editor Opens in Read-Only Mode / Action Forbidden',
        paragraphs: [
          'Check your workspace badge role on Workspace Details or in the Editor header. Accounts assigned the VIEWER role intentionally open files read-only and cannot modify code, execute containers, or create/delete files.',
          'Ask a workspace OWNER or ADMIN to upgrade your role to MEMBER if you need edit permissions.',
        ],
      },
      {
        heading: 'Profile Photo Upload Rejected',
        paragraphs: [
          'The backend validates actual image file headers (magic bytes), extension, and byte size. Ensure the uploaded file is a genuine JPG, JPEG, PNG, or WebP image (not a renamed SVG, PDF, or text file) and is 2 MB or smaller.',
        ],
      },
    ],
  },
]
