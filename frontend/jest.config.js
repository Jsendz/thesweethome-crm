// Pin every test run to the agency's time zone. The local-vs-UTC date tests
// (OfferSection's submitted-date default, DealDetailView's occurred-at
// default) can only tell the two apart when local time isn't UTC - on a UTC
// CI runner a toISOString()-based bug would otherwise pass silently. Set
// here, before any worker starts, so every worker inherits it.
process.env.TZ = "Europe/Andorra";

const nextJest = require("next/jest");

const createJestConfig = nextJest({ dir: "./" });

/** @type {import('jest').Config} */
const customJestConfig = {
  setupFilesAfterEnv: ["<rootDir>/jest.setup.js"],
  testEnvironment: "jest-environment-jsdom",
};

module.exports = createJestConfig(customJestConfig);
